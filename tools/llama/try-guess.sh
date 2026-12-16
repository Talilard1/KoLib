#!/bin/sh
# Tries each model guessing ahead with its own guesser (speculative decoding) with KoLib's own engine, on this computer:
# Qwen3.5 2B and 4B with their guessing layer (taken out of a Hugging Face upload made with it, as the app does, by
# tools/llama/guesser-part.py) and Gemma 4 E2B with Google's small assistant model made for it; and both guessing from
# the words alone. At temperature 0 each token is the likeliest either way, so an answer should come out the same with
# guessing and without (or nearly: a near tie can tip the other way when tokens are read together). Shows how many
# guesses were right and how fast each answer came. The engine guesses only while that's quicker; "always" runs guess
# at every step, to time guessing itself. Fails if a guesser couldn't be used or something went wrong with it.
#   try-guess.sh [models folder]
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
M="${1:-/tmp/kl-models}"
B=/tmp/kl-try
P="$M/parts"
mkdir -p "$M" "$P"
get() { [ -s "$M/$3" ] || curl -sSfL --retry 3 -o "$M/$3" "https://huggingface.co/$1/resolve/$2/$3"; }
get unsloth/Qwen3.5-2B-GGUF main Qwen3.5-2B-Q4_0.gguf
get unsloth/Qwen3.5-4B-GGUF main Qwen3.5-4B-Q4_0.gguf
get ggml-org/gemma-4-E2B-it-GGUF main gemma-4-E2B-it-Q4_0.gguf
get AtomicChat/gemma-4-E2B-it-assistant-GGUF c540008a0f33650558acdc87c823f7d1591191e3 gemma-4-E2B-it-assistant.Q8_0.gguf
get AtomicChat/gemma-4-E4B-it-assistant-GGUF d87ced306ffb9d82e032e60b34beef4a702e308b gemma-4-E4B-it-assistant.Q8_0.gguf
echo "== the files"
ls -l "$M"
sha256sum "$M"/gemma-4-E*-assistant.Q8_0.gguf
for f in Qwen3.5-2B-Q4_0.gguf Qwen3.5-4B-Q4_0.gguf gemma-4-E2B-it-Q4_0.gguf gemma-4-E2B-it-assistant.Q8_0.gguf gemma-4-E4B-it-assistant.Q8_0.gguf; do
  echo "-- $f"
  python3 -I "$HERE/guesser-part.py" "$M/$f" | head -40
done
echo "== the guessing layers, taken out of uploads made with them"
for s in 0.8B:e84039e503be9c81c5bfe3f0b0d00a7636894d9d 2B:d4a4b305fe76ab01b541278d3078cd25c825530a \
         4B:dd65086bdcdd7a8f242a2e54cfe11caf8cd51097 9B:8cb5bdfc8128b40f77703e7a60c5e059ed317d32; do
  size="${s%%:*}"; commit="${s#*:}"
  url="https://huggingface.co/prithivMLmods/Qwen3.5-$size-MTP-GGUF/resolve/$commit/Qwen3.5-$size.Q8_0.gguf"
  echo "-- Qwen3.5 $size ($url)"
  [ -s "$P/Qwen3.5-$size-guesser.gguf" ] || python3 -I "$HERE/guesser-part.py" "$url" "$P/Qwen3.5-$size-guesser.gguf"
done
ls -l "$P"
cmake -S "$HERE/try" -B "$B" -G Ninja > /dev/null
cmake --build "$B" -j "$(nproc)" > "$B.log" 2>&1 || { tail -60 "$B.log"; exit 1; }
SYS="You are a helpful assistant. Answer plainly."
Q1="In about 150 words, tell the story of Pride and Prejudice."
Q2="Now list five of its characters, one line each."
T="${KL_THREADS:-$(nproc)}"
bad=0
# Pieces written a second, over all of a run's answers.
rate() { sed -n 's/.* \([0-9]*\) pieces in \([0-9.]*\)s.*/\1 \2/p' "$1" | awk '{ n += $1; s += $2 } END { if (s > 0) printf "%.1f", n / s; else print "?" }'; }
# Guesses right out of those made, over all of a run's answers.
right() { sed -n 's/^\[guessed: \([0-9]*\) guessed tokens, \([0-9]*\) right.*/\1 \2/p' "$1" | awk '{ g += $1; r += $2 } END { if (g > 0) printf "%d of %d (%.0f%%)", r, g, 100 * r / g; else print "none" }'; }
# run <name> <model> [VAR=value ...]: one run at temperature 0 (or KL_TEMP), its answers in /tmp/<name>.txt.
run() {
  name="$1"; model="$2"; shift 2
  echo "== $(basename "$model"), $name"
  env KL_TEMP=0 KL_THREADS=$T "$@" "$B/try" "$model" 4096 220 "$SYS" "$Q1" "$Q2" > "/tmp/$name.txt" 2> "/tmp/$name.err" || { echo "FAILED"; tail -20 "/tmp/$name.err"; bad=1; }
  grep '^\[' "/tmp/$name.err" || true
  if grep -q ', error: \|, note: ' "/tmp/$name.err"; then echo "SOMETHING WENT WRONG"; bad=1; fi
}
# expect <name> <kind>: the run guessed with that kind of guesser.
expect() {
  if ! grep -q "^\[guesser: $2\]" "/tmp/$1.err"; then echo "NOT GUESSING WITH: $2"; bad=1; fi
}
same() {
  if cmp -s "/tmp/$1.txt" "/tmp/$2.txt"; then echo "SAME ANSWER ($1, $2)"; else echo "ANSWERS DIFFER ($1, $2):"; diff "/tmp/$1.txt" "/tmp/$2.txt" | head -20; fi
}
for size in 2B 4B; do
  model="$M/Qwen3.5-$size-Q4_0.gguf"
  part="$P/Qwen3.5-$size-guesser.gguf"
  run alone "$model"
  run own "$model" KL_GUESSER="$part"
  expect own own
  run own-always "$model" KL_GUESSER="$part" KL_ALWAYS_GUESS=1
  expect own-always own
  run words "$model" KL_GUESS=1
  expect words words
  run words-always "$model" KL_GUESS=1 KL_ALWAYS_GUESS=1
  run own-warm "$model" KL_GUESSER="$part" KL_TEMP=0.7
  same alone own; same alone own-always; same alone words-always
  echo "SPEED Qwen3.5 $size: $(rate /tmp/alone.err) pieces a second alone; with its own guesser $(rate /tmp/own.err) (always guessing $(rate /tmp/own-always.err), $(right /tmp/own-always.err) right); from the words $(rate /tmp/words.err) (always guessing $(rate /tmp/words-always.err), $(right /tmp/words-always.err) right)"
  echo "--- alone:"; cat /tmp/alone.txt; echo
  echo "--- with its own guesser, at 0.7:"; cat /tmp/own-warm.txt; echo
done
model="$M/gemma-4-E2B-it-Q4_0.gguf"
helper="$M/gemma-4-E2B-it-assistant.Q8_0.gguf"
run alone "$model"
run own "$model" KL_GUESSER="$helper"
expect own own
run own-always "$model" KL_GUESSER="$helper" KL_ALWAYS_GUESS=1
expect own-always own
run words-always "$model" KL_GUESS=1 KL_ALWAYS_GUESS=1
run own-warm "$model" KL_GUESSER="$helper" KL_TEMP=0.7
# The wrong guesser is turned away, and the model works without it.
echo "== gemma-4-E2B-it-Q4_0.gguf, with Qwen3.5 2B's guesser"
env KL_TEMP=0 KL_THREADS=$T KL_GUESSER="$P/Qwen3.5-2B-guesser.gguf" "$B/try" "$model" 4096 40 "$SYS" "Say hello." > /tmp/wrong.txt 2> /tmp/wrong.err || { echo "FAILED"; bad=1; }
grep '^\[' /tmp/wrong.err || true
if grep -q "^\[guesser: words, note: guesser doesn't fit\]" /tmp/wrong.err; then echo "WRONG GUESSER TURNED AWAY"; else echo "WRONG GUESSER NOT TURNED AWAY"; bad=1; fi
same alone own; same alone own-always
echo "SPEED Gemma 4 E2B: $(rate /tmp/alone.err) pieces a second alone; with its own guesser $(rate /tmp/own.err) (always guessing $(rate /tmp/own-always.err), $(right /tmp/own-always.err) right); from the words, always guessing $(rate /tmp/words-always.err), $(right /tmp/words-always.err) right"
echo "--- alone:"; cat /tmp/alone.txt; echo
echo "--- with its own guesser, at 0.7:"; cat /tmp/own-warm.txt; echo
exit $bad
