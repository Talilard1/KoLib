#!/bin/sh
# Packs the files given, encrypts them for the preview's builder (the public key beside this script) and puts them on
# an orphan branch of their own, replacing what was there. Only the holder of the private key can read them.
#   .github/send-back.sh BRANCH FILE...
set -e
branch="$1"; shift
here="$(pwd)"
work="$(mktemp -d)"
tar -czf "$work/out.tgz" --ignore-failed-read "$@" 2>/dev/null || tar -czf "$work/out.tgz" --ignore-failed-read "$@" || true
openssl rand -out "$work/k" 32
openssl enc -aes-256-cbc -pbkdf2 -salt -in "$work/out.tgz" -out "$work/out.enc" -pass "file:$work/k"
openssl pkeyutl -encrypt -pubin -inkey "$here/.github/ci-out.pub" -pkeyopt rsa_padding_mode:oaep -in "$work/k" -out "$work/key.enc"
rm -f "$work/out.tgz" "$work/k"
cd "$work"
split -b 90m out.enc out.enc.part.
rm out.enc
git init -q -b "$branch" .
git add .
git -c user.name=ci -c user.email=ci@localhost commit -qm "${GITHUB_SHA} ${GITHUB_RUN_ID} ${OUTCOME:-done}"
git push -q -f "https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" "$branch:$branch"
