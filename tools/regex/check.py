"""
Compiles every regex in the app's Kotlin with ICU, the regex engine Android's java.util.regex uses. The JVM's engine
(the one the unit tests run on) takes some patterns that ICU won't, such as a lone "}", so a pattern can pass every
test and still stop the app on a phone. CI runs it before each build and with the tests (RegexOnAndroidTest runs it
too), and it can be run by hand:

  python3 tools/regex/check.py      (-v also lists the calls it couldn't check)

With --stdin it checks the patterns it's given instead, one JSON object a line ({"at", "pattern", "flags"}): how
RegexOnAndroidTest checks the patterns the app builds as it runs (a title format read back).

Finds Regex("..."), "...".toRegex() and Pattern.compile("..."), with the pieces a pattern is built from: other string
literals joined with +, and the vals and consts its $NAME and ${NAME} name. A piece only known when the app runs is
stood in for by a plain letter (or a digit inside {}), so the rest of the pattern is still checked; those are counted.

Needs ICU's library (libicui18n) on the machine; says which patterns don't compile, and exits 1 if any don't.
"""
import ctypes, glob, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'java')

# uregex_open's flags (unicode/uregex.h), from the RegexOption or Pattern flag a call names.
FLAGS = {'IGNORE_CASE': 2, 'CASE_INSENSITIVE': 2, 'COMMENTS': 4, 'MULTILINE': 8, 'DOT_MATCHES_ALL': 32, 'DOTALL': 32,
         'UNIX_LINES': 1}

ESC = {'n': '\n', 't': '\t', 'r': '\r', 'b': '\b', '"': '"', '\\': '\\', '$': '$', "'": "'"}
IDENT = re.compile(r'[A-Za-z_][A-Za-z0-9_]*')
NAME = re.compile(r'[A-Za-z_][A-Za-z0-9_.]*')
CALL = re.compile(r'(?<![A-Za-z0-9_.])(?:kotlin\.text\.)?Regex\(|Pattern\.compile\(|\.toRegex\(')
VAL = re.compile(r'\b(?:const\s+)?val\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*String\s*)?=\s*(?=["A-Za-z])')


def icu():
    for v in range(90, 55, -1):
        try:
            lib = ctypes.CDLL(f'libicui18n.so.{v}')
            return getattr(lib, f'uregex_open_{v}'), getattr(lib, f'uregex_close_{v}'), v
        except (OSError, AttributeError):
            continue
    sys.exit('ICU (libicui18n) not found.')


def skip_space(src, i):
    while i < len(src):
        if src[i] in ' \t\r\n':
            i += 1
        elif src.startswith('//', i):
            n = src.find('\n', i)
            i = len(src) if n < 0 else n
        else:
            break
    return i


def char_end(src, i):
    """src[i] is the ' of a Kotlin char literal: the index just after it."""
    return src.index("'", i + 1 + (src[i + 1] == '\\') + (src[i + 2] == 'u' and src[i + 1] == '\\') * 4) + 1


def block_end(src, i, open_, close):
    """src[i] is open_: the index just after its matching close, skipping strings and chars."""
    depth, j = 0, i
    while j < len(src):
        c = src[j]
        if c == '"':
            _, j = string_at(src, j)
            continue
        if c == "'":
            j = char_end(src, j)
            continue
        if c == open_:
            depth += 1
        elif c == close:
            depth -= 1
            if depth == 0:
                return j + 1
        j += 1
    return len(src)


def string_at(src, i):
    """The Kotlin string literal at src[i] as pieces (text, or ('$', expression)), and the index just after it."""
    raw = src.startswith('"""', i)
    j = i + (3 if raw else 1)
    pieces, text = [], []
    while True:
        if raw and src.startswith('"""', j):
            # A raw string ends at its last run of quotes: """a"""" is a" .
            while src.startswith('""""', j):
                text.append('"')
                j += 1
            j += 3
            break
        c = src[j]
        if not raw and c == '"':
            j += 1
            break
        if not raw and c == '\\':
            n = src[j + 1]
            if n == 'u':
                text.append(chr(int(src[j + 2:j + 6], 16)))
                j += 6
            else:
                text.append(ESC.get(n, '\\' + n))
                j += 2
            continue
        if c == '$' and j + 1 < len(src) and (src[j + 1] == '{' or IDENT.match(src, j + 1)):
            pieces.append(''.join(text))
            text = []
            if src[j + 1] == '{':
                e = block_end(src, j + 1, '{', '}')
                pieces.append(('$', src[j + 2:e - 1].strip()))
                j = e
            else:
                m = IDENT.match(src, j + 1)
                pieces.append(('$', m.group(0)))
                j = m.end()
            continue
        text.append(c)
        j += 1
    pieces.append(''.join(text))
    return [p for p in pieces if p != ''], j


def expression_at(src, i):
    """Strings and names joined with +, from src[i]: pieces, and the index just after the expression."""
    pieces = []
    while True:
        i = skip_space(src, i)
        if src.startswith('"', i):
            p, i = string_at(src, i)
            pieces += p
        else:
            m = NAME.match(src, i)
            if not m:
                return pieces, i
            after = skip_space(src, m.end())
            if src.startswith('(', after):
                # A call, such as Regex.escape(word): only known when the app runs.
                e = block_end(src, after, '(', ')')
                pieces.append(('$', src[i:e]))
                i = e
            else:
                pieces.append(('$', m.group(0)))
                i = m.end()
        k = skip_space(src, i)
        if src.startswith('+', k) and not src.startswith('+=', k):
            i = k + 1
            continue
        return pieces, i


def values(files):
    """Every val and const whose whole value is a string built from literals and other such names: by file, and by
    name across all the files (a name is looked up in its own file first)."""
    raw = {}
    for path, src in files:
        for m in VAL.finditer(src):
            try:
                pieces, end = expression_at(src, m.end())
            except (ValueError, IndexError):
                continue
            nxt = src[skip_space(src, end):skip_space(src, end) + 1]
            # Not "val x = "a".lowercase()" or "val x = a ?: b".
            if not pieces or src[end:end + 1] == '.' or nxt in ('.', '?', '!', '['):
                continue
            if any(isinstance(p, tuple) and not NAME.fullmatch(p[1]) for p in pieces):
                continue
            if not any(isinstance(p, str) for p in pieces):
                continue
            raw.setdefault((path, m.group(1)), pieces)
    known = {}
    def look(path, name):
        short = name.split('.')[-1]
        if (path, short) in known:
            return known[(path, short)]
        others = [v for (f, n), v in known.items() if n == short]
        return others[0] if len(set(others)) == 1 else None
    for _ in range(6):
        for (path, name), pieces in raw.items():
            if (path, name) in known:
                continue
            parts = [p if isinstance(p, str) else look(path, p[1]) for p in pieces]
            if None not in parts:
                known[(path, name)] = ''.join(parts)
    return lambda path, name: look(path, name)


def resolve(pieces, known, path):
    """The pattern, and how many of its pieces are only known when the app runs."""
    out, unknown = [], 0
    for p in pieces:
        if isinstance(p, str):
            out.append(p)
            continue
        name = p[1]
        if name == "'$'":
            out.append('$')
        elif known(path, name) is not None:
            out.append(known(path, name))
        else:
            unknown += 1
            # A stand-in that's valid where the piece goes: a digit in a {m,n}, a letter elsewhere.
            out.append('1' if re.search(r'\{\d*,?$', ''.join(out)) else 'x')
    return ''.join(out), unknown


def patterns():
    paths = sorted(glob.glob(os.path.join(SRC, '**', '*.kt'), recursive=True))
    files = [(p, open(p, encoding='utf-8').read()) for p in paths]
    known = values(files)
    for path, src in files:
        for m in CALL.finditer(src):
            where = os.path.relpath(path, SRC) + ':' + str(src[:m.start()].count('\n') + 1)
            call_end = block_end(src, m.end() - 1, '(', ')')
            if m.group(0) == '.toRegex(':
                # The literal just before: "...".toRegex(), """...""".toRegex().
                k = m.start()
                if src[k - 1] != '"':
                    yield where, None, 0, 0
                    continue
                if src.endswith('"""', 0, k):
                    start = src.rfind('"""', 0, k - 3)
                else:
                    start = k - 2
                    while not (src[start] == '"' and src[start - 1] != '\\'):
                        start -= 1
                pieces, _ = string_at(src, start)
                args = src[m.end():call_end]
            else:
                pieces, end = expression_at(src, m.end())
                args = src[end:call_end]
            if 'LITERAL' in args:
                continue
            p, unknown = resolve(pieces, known, path)
            if not pieces or unknown == len(pieces):
                # Regex(pattern), with the pattern not written here as a string.
                yield where, None, 0, 0
                continue
            flags = 0
            for name, bit in FLAGS.items():
                if re.search(r'\b' + name + r'\b', args):
                    flags |= bit
            yield where, p, flags, unknown


def given():
    """--stdin: patterns the app builds as it runs, one JSON object a line: {"at": ..., "pattern": ..., "flags": n}."""
    import json
    for line in sys.stdin:
        if line.strip():
            o = json.loads(line)
            yield o.get('at', 'given'), o['pattern'], int(o.get('flags', 0)), False


def main():
    uopen, uclose, v = icu()
    uopen.restype = ctypes.c_void_p
    uopen.argtypes = [ctypes.c_char_p, ctypes.c_int32, ctypes.c_uint32, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int32)]
    uclose.argtypes = [ctypes.c_void_p]
    count, bad, partly, unseen = 0, 0, 0, []
    for at, p, flags, unknown in (given() if '--stdin' in sys.argv else patterns()):
        if p is None:
            unseen.append(at)
            continue
        count += 1
        partly += 1 if unknown else 0
        b = p.encode('utf-16-le')
        status = ctypes.c_int32(0)
        r = uopen(b, len(b) // 2, flags, None, ctypes.byref(status))
        if r:
            uclose(r)
        if '-p' in sys.argv:
            print(at, repr(p))
        if status.value > 0:
            bad += 1
            print(f"Won't compile on Android (ICU error {status.value}): {at}\n    {p}")
    print(f'ICU {v}: {count} patterns checked ({partly} with a piece only known when the app runs), '
          f"{bad} that won't compile on Android, {len(unseen)} built from values not written here.")
    if '-v' in sys.argv:
        for at in unseen:
            print('  not checked:', at)
    sys.exit(1 if bad else 0)


if __name__ == '__main__':
    main()
