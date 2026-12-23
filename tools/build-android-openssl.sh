#!/usr/bin/env bash
# Build Android target archives once on Linux; usable on any developer host.
set -euo pipefail
if [[ $# -lt 1 || $# -gt 3 || $(uname -s) != Linux ]]; then
    echo "Usage (Linux only): $0 ANDROID_NDK_ROOT [output-directory] [openssl-source-archive]" >&2
    exit 2
fi
repo=$(cd -- "$(dirname -- "$0")/.." && pwd)
ndk=$(realpath "$1")
output=$(realpath -m "${2:-$repo/third_party/openssl-android}")
version=3.5.6
api=26
sha=deae7c80cba99c4b4f940ecadb3c3338b13cb77418409238e57d7f31f2a3b736
jobs=${OCTET_OPENSSL_JOBS:-$(nproc)}
if [[ ! "$jobs" =~ ^[1-9][0-9]*$ || -e "$output" ]]; then
    echo 'Choose a nonexistent output directory and a positive OCTET_OPENSSL_JOBS.' >&2
    exit 2
fi
ndk_bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ ! -x "$ndk_bin/clang" || ! -f "$ndk/source.properties" ]]; then
    echo "Invalid Linux x86_64 Android NDK: $ndk" >&2
    exit 2
fi
mkdir -p -- "$(dirname -- "$output")"
work=$(mktemp -d "$(dirname -- "$output")/.octet-openssl.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
source_archive="$work/openssl-$version.tar.gz"
if [[ $# -eq 3 ]]; then
    cp -- "$3" "$source_archive"
elif [[ -n ${OCTET_NATIVE_ARCHIVES:-} ]]; then
    cp -- "$OCTET_NATIVE_ARCHIVES/openssl-$version.tar.gz" "$source_archive"
else
    curl --fail --location --retry 2 -o "$source_archive" \
        "https://github.com/openssl/openssl/releases/download/openssl-$version/openssl-$version.tar.gz"
fi
printf '%s  %s\n' "$sha" "$source_archive" | sha256sum --check
mkdir "$work/bundle"
tar -xzf "$source_archive" -C "$work"
source_dir="$work/openssl-$version"
export ANDROID_NDK_ROOT="$ndk"
export PATH="$ndk_bin:$PATH"
for abi in arm64-v8a armeabi-v7a x86_64; do
    case "$abi" in
        arm64-v8a) platform=android-arm64 ;;
        armeabi-v7a) platform=android-arm ;;
        x86_64) platform=android-x86_64 ;;
    esac
    echo "Building OpenSSL $version for $abi (API $api)"
    mkdir "$work/build-$abi"
    (
        cd "$work/build-$abi"
        perl "$source_dir/Configure" "$platform" "-D__ANDROID_API__=$api" \
            "--prefix=$work/bundle/$abi" --libdir=lib \
            no-shared no-tests no-apps no-module -fPIC -fvisibility=hidden
        make -j"$jobs" build_libs
        make install_dev
    )
    test -f "$work/bundle/$abi/lib/libcrypto.a"
    test -f "$work/bundle/$abi/lib/libssl.a"
    test -f "$work/bundle/$abi/include/openssl/configuration.h"
done
ndk_revision=$(sed -n 's/^Pkg.Revision[[:space:]]*=[[:space:]]*//p' "$ndk/source.properties")
printf 'version=%s\napi=%s\nndk=%s\nsource_sha256=%s\n' "$version" "$api" "$ndk_revision" "$sha" \
    > "$work/bundle/octet-openssl-manifest.txt"
cp -- "$source_dir/LICENSE.txt" "$work/bundle/LICENSE.txt"
mv -- "$work/bundle" "$output"
printf 'Android OpenSSL bundle ready: %s\n' "$output"
