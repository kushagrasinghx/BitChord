#!/usr/bin/env bash
# Builds a minimal static FFmpeg (ac3_fixed encoder + libswresample + libavutil)
# for Android TV ABIs into tv/src/main/cpp/ac3enc/prebuilt/<abi>/ so TV's
# ac3enc JNI library links statically without touching the phone (:app) build.
#
#   ffmpeg --disable-everything --enable-encoder=ac3_fixed
#
# ac3_fixed accepts S32P planar input; swresample converts incoming PCM
# (8/16/24/32-bit LE/BE or Float32, any sample rate, 1..8+ channels) to 5.1
# S32P at 32/44.1/48 kHz cleanly.
#
# Usage: tools/build_ffmpeg_ac3_tv.sh [ffmpeg-tag]
set -euo pipefail
cd "$(dirname "$0")/.."

FFMPEG_TAG="${1:-${FFMPEG_TAG:-n7.1.1}}"
OUT="tv/src/main/cpp/ac3enc/prebuilt"
API=26

NDK="${NDK_DIR:-${ANDROID_NDK:-}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ]; then
  NDK="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$NDK" ]; then
  echo "ERROR: no NDK found (set NDK_DIR or ANDROID_HOME)" >&2
  exit 1
fi

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) HOST="windows-x86_64" ;;
  Darwin) HOST="darwin-x86_64" ;;
  *) HOST="linux-x86_64" ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST/bin"

build_abi() {
  local arch="$1" abi="$2" clang="$3" extra="$4"
  local prefix
  prefix="$(pwd)/$OUT/$abi"
  mkdir -p "$prefix"
  if [ -f "$prefix/lib/libavfilter.a" ] && [ -f "$prefix/lib/libavcodec.a" ] && [ -f "$prefix/lib/libswresample.a" ] && [ -f "$prefix/.tag" ] && [ "$(cat "$prefix/.tag")" = "$FFMPEG_TAG" ]; then
    echo "$abi: already at $FFMPEG_TAG, skipping"
    return 0
  fi
  local src
  src="$(mktemp -d)/ffmpeg"
  echo "$abi: cloning ffmpeg $FFMPEG_TAG ..."
  git clone --depth 1 --branch "$FFMPEG_TAG" https://github.com/FFmpeg/FFmpeg.git "$src" 2>&1 | tail -1
  echo "$abi: configuring + building ..."
  (
    cd "$src"
    ./configure \
      --target-os=android --arch="$arch" --cpu=generic \
      --cc="$TOOLCHAIN/$clang" --enable-cross-compile \
      --disable-everything --enable-encoder=ac3_fixed \
      --enable-avcodec --enable-avutil --enable-swresample --enable-avfilter \
      --enable-filter=abuffer,abuffersink,aformat,aresample,surround \
      --disable-programs --disable-doc --disable-network \
      --disable-avdevice --disable-avformat --disable-swscale \
      --disable-x86asm --disable-asm \
      --disable-shared --enable-static --enable-pic \
      --prefix="$prefix" $extra
    make -j"$(nproc 2>/dev/null || echo 4)" \
      libavfilter/libavfilter.a libavcodec/libavcodec.a libavutil/libavutil.a libswresample/libswresample.a
    make install-headers install-libs
  )
  echo "$FFMPEG_TAG" > "$prefix/.tag"
  rm -rf "$(dirname "$src")"
  ls -la "$prefix/lib"
}

FFMPEG_ABIS="${FFMPEG_ABIS:-arm64-v8a armeabi-v7a x86_64}"

case " $FFMPEG_ABIS " in
  *" arm64-v8a "*)
    build_abi aarch64 arm64-v8a "aarch64-linux-android${API}-clang" ""
    ;;
esac
case " $FFMPEG_ABIS " in
  *" armeabi-v7a "*)
    build_abi arm armeabi-v7a "armv7a-linux-androideabi${API}-clang" "--cpu=armv7-a --enable-neon --extra-cflags=-mfloat-abi=softfp"
    ;;
esac
case " $FFMPEG_ABIS " in
  *" x86_64 "*)
    build_abi x86_64 x86_64 "x86_64-linux-android${API}-clang" ""
    ;;
esac

echo "done."
ls -la "$OUT"/*/lib || true
