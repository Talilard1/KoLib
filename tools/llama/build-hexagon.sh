#!/bin/sh
# Builds the part of KoLib's AI engine that runs models on a Snapdragon's AI chip (its Hexagon NPU), for 64-bit Arm,
# and puts it in app/src/main/jniLibs/arm64-v8a beside the rest of the engine (see build-android.sh).
#
# It needs Qualcomm's Hexagon SDK, so it's run inside the Snapdragon toolchain's Docker image, which has it:
#
#   docker run --rm -u $(id -u):$(id -g) -v "$PWD":/workspace -w /workspace \
#     ghcr.io/snapdragon-toolchain/arm64-android:v0.8 sh tools/llama/build-hexagon.sh
#
# Two kinds of file come out: libggml-hexagon.so, which the app loads like the graphics chip's part, and a
# libggml-htp-vNN.so for each generation of AI chip, which the chip itself runs. The app finds them in its library
# folder. Without them the app still runs models, on the processor or the graphics chip.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
BUILD="${KL_HEX_BUILD:-$ROOT/build/hexagon}"
NDK="${ANDROID_NDK:-${ANDROID_NDK_ROOT:-/opt/android-ndk-r28b}}"
SDK="${HEXAGON_SDK_ROOT:-/opt/hexagon/6.7.0.0}"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"

# KoLib's own changes to llama.cpp's AI chip part (tools/llama/patches): it lets go of its link to the chip when no
# model uses it, so a link gone bad (after the device has slept for hours, say) is never used again. They're put in
# before building, where they aren't in already (CI puts them in before it starts this script).
LLAMA="$ROOT/third_party/llama.cpp"
for P in "$HERE"/patches/*.patch; do
  [ -f "$P" ] || continue
  if grep -q ggml_backend_hexagon_dev_reset "$LLAMA/ggml/src/ggml-hexagon/ggml-hexagon.cpp"; then break; fi
  if command -v git >/dev/null 2>&1; then
    git -C "$LLAMA" apply "$P"
  elif command -v patch >/dev/null 2>&1; then
    patch -p1 -N -d "$LLAMA" < "$P"
  else
    echo "Put $P into third_party/llama.cpp first (git -C third_party/llama.cpp apply ../../tools/llama/patches/$(basename "$P"))" >&2
    exit 1
  fi
done
grep -q ggml_backend_hexagon_dev_reset "$LLAMA/ggml/src/ggml-hexagon/ggml-hexagon.cpp" || { echo "KoLib's llama.cpp changes aren't in" >&2; exit 1; }

echo "NDK: $NDK"
echo "Hexagon SDK: $SDK"
echo "Hexagon tools: ${HEXAGON_TOOLS_ROOT:-(read from the SDK)}"

# Built as the rest of the engine is (a backend loaded when the app runs), for any 64-bit Arm processor: the
# part that runs on the phone's own processor only passes work to the AI chip, so it needs nothing newer.
cmake -S "$ROOT/third_party/llama.cpp" -B "$BUILD" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=ON -DGGML_BACKEND_DL=ON -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
  -DGGML_CPU=OFF -DGGML_OPENCL=OFF -DGGML_HEXAGON=ON -DPREBUILT_LIB_DIR=android_aarch64 \
  -DHEXAGON_SDK_ROOT="$SDK" ${HEXAGON_TOOLS_ROOT:+-DHEXAGON_TOOLS_ROOT=$HEXAGON_TOOLS_ROOT} \
  -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_SERVER=OFF -DLLAMA_OPENSSL=OFF
# The AI chip's own parts are projects of their own, one for each generation of chip (they don't come with the first).
cmake --build "$BUILD" --target ggml-hexagon htp-v73 htp-v75 htp-v79 htp-v81 htp-v85 ${KL_HEX_JOBS:+-j $KL_HEX_JOBS}

mkdir -p "$OUT"
rm -f "$OUT"/libggml-hexagon.so "$OUT"/libggml-htp-*.so
cp "$(find "$BUILD" -name libggml-hexagon.so | head -n 1)" "$OUT/"
find "$BUILD" -name 'libggml-htp-v*.so' -exec cp {} "$OUT/" \;
# The part on the phone's processor is made smaller; the AI chip's are left as the SDK made them.
"$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)/llvm-strip" --strip-unneeded "$OUT/libggml-hexagon.so"
ls -la "$OUT"/libggml-hexagon.so "$OUT"/libggml-htp-*.so
