# Native dependencies

Android CMake builds the following pinned source archives and links the static
libraries into `liboctet.so`.

| Dependency | Upstream source | SHA-256 | License |
| --- | --- | --- | --- |
| curl 8.24.0 | [Release archive](https://curl.se/download/curl-8.24.0.tar.xz) | `fc2186817a3966cc99567da5d7284bcd5ed0538d654a634f666ebeeeebe4b174` | [curl](../app/src/main/assets/licenses/curl.txt) |
| Mbed TLS 3.6.7 | [Release archive](https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.7/mbedtls-3.6.7.tar.bz2) | `a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6` | [Apache-2.0 option](../app/src/main/assets/licenses/mbedtls.txt) |

The APK includes the license notices under `assets/licenses`. See
[Android CMake dependency options](../app/src/main/cpp/engine/dependencies.cmake)
for the protocol, TLS and static linking settings. The Android build uses
Mbed TLS for HTTPS and Android's system CA directory for trust. On existing
Android kernels the TLS library reads entropy from the kernel RNG at
`/dev/urandom`.

For an offline build, put the two unmodified archives in a local directory
under the filenames shown in the release links. Set `OCTET_NATIVE_ARCHIVES`
to that directory before the first CMake configuration. CMake verifies the same
SHA-256 digests for local and downloaded archives. Keep the archives outside Git.
Host tests use a system libcurl development package.
