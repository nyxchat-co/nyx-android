#!/usr/bin/env bash
# Builds the minimal LGPL FFmpeg that Nyx desktop uses for voice notes (AAC-LC through pipes) on Linux.
# Usage: build-linux.sh <version> <source-sha256> <output-dir>
# The result is one executable, <output-dir>/ffmpeg, plus the configure line in <output-dir>/buildconf.txt. FFmpeg's own code is
# static, glibc is not: the binary needs the glibc of the system that built it, which the workflow keeps at 2.31 (Ubuntu 20.04).
set -euo pipefail

version=$1
source_sha256=$2
out=$(realpath -m "$3")

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$out"

tarball=ffmpeg-$version.tar.xz
curl -fsSL --retry 3 -o "$work/$tarball" "https://ffmpeg.org/releases/$tarball"
echo "$source_sha256  $work/$tarball" | sha256sum -c -
curl -fsSL --retry 3 -o "$work/$tarball.asc" "https://ffmpeg.org/releases/$tarball.asc"
curl -fsSL --retry 3 -o "$work/key.asc" "https://ffmpeg.org/ffmpeg-devel.asc"
export GNUPGHOME="$work/gnupg"
mkdir -m 700 "$GNUPGHOME"
gpg --batch --import "$work/key.asc"
gpg --batch --status-fd 1 --verify "$work/$tarball.asc" "$work/$tarball" | grep -q 'VALIDSIG FCF986EA15E6E293A5644F10B4322F04D67658D8'

tar -xf "$work/$tarball" -C "$work"
cd "$work/ffmpeg-$version"

# Only what FfmpegTool's two commands use: s16le in, native aac encoder, adts out; adts/aac in, native aac decoder,
# s16le out; both on pipes. aresample (with its buffer endpoints) does the -ar/-ac conversion.
./configure \
  --disable-everything --disable-gpl --disable-nonfree --disable-autodetect --disable-network --disable-doc \
  --disable-programs --enable-ffmpeg \
  --disable-shared --enable-static --disable-debug --enable-stripping \
  --disable-avdevice --disable-swscale \
  --enable-encoder=aac,pcm_s16le --enable-decoder=aac,pcm_s16le \
  --enable-muxer=adts,pcm_s16le --enable-demuxer=aac,pcm_s16le \
  --enable-parser=aac --enable-protocol=file,pipe \
  --enable-filter=aresample,aformat,anull,abuffer,abuffersink

make -j"$(nproc)"
install -m 755 ffmpeg "$out/ffmpeg"
"$out/ffmpeg" -buildconf > "$out/buildconf.txt"
cp "$work/$tarball" "$out/"
