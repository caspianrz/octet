# Native dependencies

Android CMake builds the following pinned source archives and links the static
libraries into `liboctet.so`.

| Dependency | Upstream source | SHA-256 | License |
| --- | --- | --- | --- |
| curl 8.24.0 | [Release archive](https://curl.se/download/curl-8.24.0.tar.xz) | `fc2186817a3966cc99567da5d7284bcd5ed0538d654a634f666ebeeeebe4b174` | [curl](../app/src/main/assets/licenses/curl.txt) |
| Mbed TLS 3.6.7 | [Release archive](https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.7/mbedtls-3.6.7.tar.bz2) | `a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6` | [Apache-2.0 option](../app/src/main/assets/licenses/mbedtls.txt) |
| Boost 1.89.0 (headers) | [Release archive](https://archives.boost.io/release/1.89.0/source/boost_1_89_0.tar.bz2) | `85a33fa22621b4f314f8e85e1a5e2a9363d22e4f4992925d4bb3bc631b5a0c7a` | [Boost](../app/src/main/assets/licenses/boost.txt) |
| libtorrent 2.0.11 | [Release archive](https://github.com/arvidn/libtorrent/releases/download/v2.0.11/libtorrent-rasterbar-2.0.11.tar.gz) | `f0db58580f4f29ade6cc40fa4ba80e2c9a70c90265cd77332d3cdec37ecf1e6d` | [BSD](../app/src/main/assets/licenses/libtorrent.txt) |
| OpenSSL 3.5.6 | [Release archive](https://github.com/openssl/openssl/releases/download/openssl-3.5.6/openssl-3.5.6.tar.gz) | `deae7c80cba99c4b4f940ecadb3c3338b13cb77418409238e57d7f31f2a3b736` | [Apache-2.0](../app/src/main/assets/licenses/openssl.txt) |

The APK includes the license notices under `assets/licenses`. See
[Android CMake dependency options](../app/src/main/cpp/engine/dependencies.cmake)
for the protocol, TLS and static linking settings. The Android build uses
Mbed TLS for HTTPS and Android's system CA directory for trust. On existing
Android kernels the TLS library reads entropy from the kernel RNG at
`/dev/urandom`.

For an offline build, put the required unmodified archives in a local directory
under the filenames shown in the release links. Set `OCTET_NATIVE_ARCHIVES`
to that directory before the first CMake configuration. CMake verifies the same
SHA-256 digests for local and downloaded archives. Keep the archives outside Git.
Host tests use system libcurl and OpenSSL development packages.

## Android OpenSSL on Windows

The BitTorrent backend depends on OpenSSL 3.5.6. On Linux and macOS, Octet
can continue building OpenSSL from its pinned source with Make and Perl. On
Windows, use a bundle of Android static libraries compiled on Linux instead;
Android target binaries are independent of the developer host OS. No Windows
Make installation, Perl installation, or host OpenSSL libraries are needed.

On Linux, use the same Android NDK as the app and run from the repository root:

```sh
bash tools/build-android-openssl.sh "$ANDROID_HOME/ndk/30.0.16248370"
```

This verifies the pinned upstream source archive and creates the ignored
`third_party/openssl-android` directory with separate headers and `libssl.a`
/ `libcrypto.a` for `arm64-v8a`, `armeabi-v7a` and `x86_64`, plus a manifest
and license. It targets Android API 26 and keeps the existing static/PIC
build options. You can also give a nonexistent destination as the second
argument and a verified local source archive as the third argument.
Copy the complete directory to the Windows checkout under `third_party`, or
set the `OCTET_OPENSSL_ROOT` environment variable to its absolute path before
starting Android Studio. Sync Gradle again. If a stale CMake cache still refers
to the old configuration, close Android Studio and remove the generated
`app/.cxx` directory before syncing.

Keep the bundle out of Git. Do not copy Windows OpenSSL DLLs or Linux host
libraries; only the Android NDK target archives are appropriate. Rebuild the
bundle when the pinned OpenSSL version, Android API, or NDK changes and verify
16 KB ELF segment alignment of the final APK's native libraries.
