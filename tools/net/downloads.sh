#!/bin/sh
# Asks for the files KoLib downloads the way the app does (one hop at a time, User-Agent KoLib), with and without the
# headers Android's own HttpURLConnection adds, and prints what each hop answers. For when a download fails on a phone.
G2=https://huggingface.co/AtomicChat/gemma-4-E2B-it-assistant-GGUF/resolve/c540008a0f33650558acdc87c823f7d1591191e3/gemma-4-E2B-it-assistant.Q8_0.gguf
Q4=https://huggingface.co/prithivMLmods/Qwen3.5-4B-MTP-GGUF/resolve/dd65086bdcdd7a8f242a2e54cfe11caf8cd51097/Qwen3.5-4B.Q8_0.gguf
D=https://huggingface.co/buckets/xxyzz/wiktionary_stardict/resolve/20261215/en/de-en.tar.zst?download=true
M=https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_K_M.gguf

hops() { # label url extra-curl-args...
  label=$1; at=$2; shift 2
  echo "== $label"
  i=0
  while [ $i -lt 6 ]; do
    out=$(curl -s -o /dev/null -D - --max-time 8 -A KoLib "$@" "$at" 2>&1)
    code=$(printf '%s\n' "$out" | head -1 | tr -d '\r')
    loc=$(printf '%s\n' "$out" | grep -i '^location:' | head -1 | sed 's/^[Ll]ocation: *//' | tr -d '\r')
    host=$(printf '%s' "$at" | sed 's#^https://##; s#/.*##')
    echo "  $host: $code"
    printf '%s\n' "$out" | grep -iE '^(x-error|x-cache|server|via|content-range|x-amz-cf-pop|content-type):' | tr -d '\r' | sed 's/^/      /'
    [ -z "$loc" ] && break
    case "$loc" in http*) at=$loc ;; /*) at="https://$host$loc" ;; *) at="https://$host/$loc" ;; esac
    i=$((i+1))
  done
}

for round in 1 2 3; do
  echo "##### round $round $(date -u +%T)"
  for u in "G2 $G2" "Q4 $Q4" "D $D" "M $M"; do
    set -- $u
    hops "$1 plain" "$2"
    hops "$1 as Android (gzip, keep-alive)" "$2" -H 'Accept-Encoding: gzip' -H 'Connection: Keep-Alive' --http1.1
    hops "$1 HTTP/2" "$2" --http2
    hops "$1 from byte 1000 (carrying on)" "$2" -H 'Range: bytes=1000-' -H 'Accept-Encoding: gzip' --http1.1
  done
  sleep 60
done
