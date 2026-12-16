#!/bin/sh
# What the offline dictionary KoLib downloads holds (see tools/dict/look.py), and the sizes of a model or two.
# On the test computer, with [look] in the message.
set -e
cd "$(dirname "$0")/../.."
python3 tools/llama/guesser-part.py https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-E4B-it-Q4_0.gguf | head -2
D=/tmp/kl-dict
rm -rf $D && mkdir -p $D/x
curl -fsSL --retry 3 -o $D/en-en.tar.zst "https://huggingface.co/buckets/xxyzz/wiktionary_stardict/resolve/20261215/en/en-en.tar.zst?download=true"
ls -l $D/en-en.tar.zst
sha256sum $D/en-en.tar.zst
zstd -lv $D/en-en.tar.zst || true
tar --zstd -tvf $D/en-en.tar.zst
tar --zstd -xf $D/en-en.tar.zst -C $D/x
python3 tools/dict/look.py $D/x
curl -fsSL --retry 3 -o $D/zstd-jni.aar https://repo1.maven.org/maven2/com/github/luben/zstd-jni/1.5.7-7/zstd-jni-1.5.7-7.aar && unzip -l $D/zstd-jni.aar || echo "NO AAR"
