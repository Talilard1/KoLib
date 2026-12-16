#!/bin/sh
# Which offline dictionaries KoLib can download (xxyzz's Wiktionary StarDict, for each Wiktionary that explains words
# in one of KoLib's languages, and each of KoLib's languages for the words), with their sizes and checksums, and
# whether each reads the way KoLib reads it (see check.py). On the test computer, with [look] in the message.
set -e
cd "$(dirname "$0")/../.."
D=/tmp/kl-dict
B="https://huggingface.co/buckets/xxyzz/wiktionary_stardict/resolve/20261215"
curl -fsSL https://xxyzz.github.io/wiktionary_stardict/ | grep -o '<option[^>]*>[^<]*' | head -40 || true
for E in en de es fr it nl pt ru ja zh ko ro; do
  for L in en de es fr it ja ko nl pt ro ru zh; do
    rm -rf $D && mkdir -p $D/x
    if curl -fsSL --retry 3 -o $D/a.tar.zst "$B/$E/$L-$E.tar.zst?download=true"; then
      S=$(stat -c %s $D/a.tar.zst)
      H=$(sha256sum $D/a.tar.zst | cut -c1-64)
      echo "GOT $E $L $S $H"
      tar --zstd -tvf $D/a.tar.zst | grep -v '/res/' | head -8
      tar --zstd -xf $D/a.tar.zst -C $D/x --wildcards --exclude='*/res/*' --exclude='res/*'
      case $L in
        en) W="brooded house" ;; fr) W="maison mangé" ;; de) W="Haus ging" ;; es) W="casa comió" ;;
        it) W="casa mangiato" ;; nl) W="huis liep" ;; pt) W="casa comeu" ;; ro) W="casă casa" ;;
        ru) W="дом шёл" ;; ja) W="猫 食べた" ;; ko) W="고양이 먹었다" ;; zh) W="猫 貓" ;;
      esac
      python3 tools/dict/check.py $D/x "$E $L $S $H" $W || echo "CHECK FAILED $E $L"
    else
      echo "MISSING $E $L"
    fi
  done
done
rm -rf $D
