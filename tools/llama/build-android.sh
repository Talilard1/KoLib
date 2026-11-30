#!/bin/sh
# Builds KoLib's on-device language model libraries (llama.cpp and KoLib's layer over it) for Android and puts
# them in app/src/main/jniLibs, where the app's build picks them up. Run it once after cloning (and again after
# third_party/llama.cpp or app/src/main/cpp changes):
#
#   git submodule update --init --depth 1   (llama.cpp, and the OpenCL headers)
#   ANDROID_NDK=/path/to/android-sdk/ndk/29.0.14206865 tools/llama/build-android.sh
#
# Needs CMake 3.22+, Ninja and Python 3. Without these libraries the app still builds; it just can't run models on
# the device.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/../.."
: "${ANDROID_NDK:?Set ANDROID_NDK to the NDK folder}"
BUILD="${KL_LLM_BUILD:-$ROOT/build/llm}"
BIN="$(echo "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin)"

# The graphics chip (Adreno's, through OpenCL, on 64-bit Arm): its backend uses the device's own libOpenCL.so, found
# when the app runs. To build it, a stand-in with the same functions is enough. The stand-in is kept outside the
# build folders, so it's never copied into the app.
CL_HEADERS="$ROOT/third_party/OpenCL-Headers"
CL_STUB="$BUILD/opencl-stub"
mkdir -p "$CL_STUB"
sed -n 's/^\(cl[A-Za-z0-9_]*\)(.*/void \1(void) {}/p' "$CL_HEADERS/CL/cl.h" | sort -u > "$CL_STUB/opencl.c"
"$BIN/clang" --target=aarch64-linux-android29 -shared -fPIC -nostdlib -Wl,-soname,libOpenCL.so \
  -o "$CL_STUB/libOpenCL.so" "$CL_STUB/opencl.c"

for ABI in ${KL_LLM_ABIS:-arm64-v8a x86_64}; do
  GPU=""
  if [ "$ABI" = arm64-v8a ]; then
    GPU="-DGGML_OPENCL=ON -DGGML_OPENCL_EMBED_KERNELS=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON
      -DOpenCL_INCLUDE_DIR=$CL_HEADERS -DOpenCL_LIBRARY=$CL_STUB/libOpenCL.so"
  fi
  # shellcheck disable=SC2086
  cmake -S "$ROOT/app/src/main/cpp" -B "$BUILD/$ABI" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 -DCMAKE_BUILD_TYPE=Release $GPU
  ninja -C "$BUILD/$ABI" ${KL_LLM_JOBS:+-j$KL_LLM_JOBS}
  OUT="$ROOT/app/src/main/jniLibs/$ABI"
  mkdir -p "$OUT"
  rm -f "$OUT"/libkolib-llm.so "$OUT"/libllama*.so "$OUT"/libggml*.so "$OUT"/libmtmd.so
  find "$BUILD/$ABI" -name '*.so' -exec cp {} "$OUT/" \;
  # Never the stand-in for the device's own OpenCL library.
  rm -f "$OUT/libOpenCL.so"
  # Processors no phone, tablet or Chromebook has (servers'): left out, to keep the app small.
  for V in cannonlake cascadelake cooperlake icelake ivybridge piledriver sapphirerapids skylakex zen4; do rm -f "$OUT/libggml-cpu-$V.so"; done
  "$BIN/llvm-strip" --strip-unneeded "$OUT"/libkolib-llm.so "$OUT"/libllama*.so "$OUT"/libggml*.so "$OUT"/libmtmd.so
done
ls -la "$ROOT"/app/src/main/jniLibs/*/
