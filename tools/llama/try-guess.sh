#!/bin/sh
# Tries a small model guessing ahead for bigger ones (speculative decoding) with KoLib's own engine, on this computer:
# Qwen3.5 0.8B for Qwen3.5 2B and 4B. At temperature 0 each token is the likeliest either way, so an answer should come
# out the same with the helper and without (or nearly: a near tie can tip the other way when tokens are read together).
# Shows how many guesses were right and how fast each answer came, alone, with the helper, with it loaded but not
# guessing, and alone again. The engine guesses only while that's quicker, and stops for good where it's still the
# slower after its longest wait ("no more guessing"); the app then leaves the helper out for that model and chip, so
# only the first answers pay for finding out. Fails if the helper couldn't be used, or the model couldn't go back over
# the guesses it didn't agree with.
#   try-guess.sh [models folder]
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
M="${1:-/tmp/kl-models}"
B=/tmp/kl-try
mkdir -p "$M"
get() { [ -s "$M/$1" ] || curl -sSfL --retry 3 -o "$M/$1" "https://huggingface.co/unsloth/$2/resolve/main/$1"; }
get Qwen3.5-0.8B-Q4_0.gguf Qwen3.5-0.8B-GGUF
get Qwen3.5-2B-Q4_0.gguf Qwen3.5-2B-GGUF
get Qwen3.5-4B-Q4_0.gguf Qwen3.5-4B-GGUF
cmake -S "$HERE/try" -B "$B" -G Ninja > /dev/null
cmake --build "$B" -j "$(nproc)" > "$B.log" 2>&1 || { tail -60 "$B.log"; exit 1; }
SYS="You are a helpful assistant. Answer plainly."
Q1="In about 150 words, tell the story of Pride and Prejudice."
Q2="Now list five of its characters, one line each."
H="$M/Qwen3.5-0.8B-Q4_0.gguf"
T="${KL_THREADS:-$(nproc)}"
bad=0
# Pieces written a second, over all of a run's answers.
rate() { sed -n 's/.* \([0-9]*\) pieces in \([0-9.]*\)s.*/\1 \2/p' "$1" | awk '{ n += $1; s += $2 } END { if (s > 0) printf "%.1f", n / s; else print "?" }'; }
for big in Qwen3.5-2B-Q4_0.gguf Qwen3.5-4B-Q4_0.gguf; do
  echo "== $big, temperature 0, alone"
  KL_TEMP=0 KL_THREADS=$T "$B/try" "$M/$big" 4096 220 "$SYS" "$Q1" "$Q2" > /tmp/alone.txt 2> /tmp/alone.err || bad=1
  grep '^\[' /tmp/alone.err || true
  echo "== $big, temperature 0, with the helper"
  KL_TEMP=0 KL_THREADS=$T KL_HELPER="$H" "$B/try" "$M/$big" 4096 220 "$SYS" "$Q1" "$Q2" > /tmp/helped.txt 2> /tmp/helped.err || bad=1
  grep '^\[' /tmp/helped.err || true
  if cmp -s /tmp/alone.txt /tmp/helped.txt; then echo "SAME ANSWER"; else echo "ANSWERS DIFFER:"; diff /tmp/alone.txt /tmp/helped.txt | head -20; fi
  echo "== $big, temperature 0, with the helper loaded but not guessing"
  KL_TEMP=0 KL_THREADS=$T KL_HELPER="$H" KL_NO_GUESS=1 "$B/try" "$M/$big" 4096 220 "$SYS" "$Q1" "$Q2" > /tmp/idle.txt 2> /tmp/idle.err || bad=1
  grep '^\[' /tmp/idle.err || true
  echo "== $big, temperature 0, alone again"
  KL_TEMP=0 KL_THREADS=$T "$B/try" "$M/$big" 4096 220 "$SYS" "$Q1" "$Q2" > /tmp/again.txt 2> /tmp/again.err || bad=1
  grep '^\[' /tmp/again.err || true
  echo "SPEED: $(rate /tmp/alone.err) pieces a second alone, $(rate /tmp/helped.err) with the helper, $(rate /tmp/idle.err) with it loaded but not guessing, $(rate /tmp/again.err) alone again"
  if grep -q "stopped:" /tmp/helped.err; then echo "THE HELPER STOPPED"; bad=1; fi
  if ! grep -q "helper: guessing ahead" /tmp/helped.err; then echo "NO HELPER"; bad=1; fi
  echo "== $big, temperature 0.7, with the helper"
  KL_TEMP=0.7 KL_THREADS=$T KL_HELPER="$H" "$B/try" "$M/$big" 4096 220 "$SYS" "$Q1" "$Q2" > /tmp/warm.txt 2> /tmp/warm.err || bad=1
  grep '^\[' /tmp/warm.err || true
  if grep -q "stopped:" /tmp/warm.err; then echo "THE HELPER STOPPED"; bad=1; fi
  echo "--- alone:"; cat /tmp/alone.txt; echo
  echo "--- with the helper:"; cat /tmp/helped.txt; echo
  echo "--- with the helper, at 0.7:"; cat /tmp/warm.txt; echo
done
exit $bad
