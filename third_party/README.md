# Native dependencies

Android CMake builds the following pinned source archives and links the static
libraries into `liboctet.so`.

| Dependency | Upstream source | SHA-256 | License |
| --- | --- | --- | --- |
| curl 8.24.0 | [Release archive](https://curl.se/download/curl-8.24.0.tar.xz) | `fc2186817a3966cc99567da5d7284bcd5ed0538d654a634f666ebeeeebe4b174` | [curl](../app/src/main/assets/licenses/curl.txt) |
| Mbed TLS 3.6.7 | [Release archive](https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.7/mbedtls-3.6.7.tar.bz2) | `a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6` | [Apache-2.0 option](../app/src/main/assets/licenses/mbedtls.txt) |
| Boost 1.89.0 (headers) | [Release archive](https://archives.boost.io/release/1.89.0/source/boost_1_89_0.tar.bz2) | `85a33fa22621b4f314f8e85e1a5e2a9363d22e4f4992925d4bb3bc631b5a0c7a` | [Boost](../app/src/main/assets/licenses/boost.txt) |
| libtorrent 2.0.11 | [Release archive](https://github.com/arvidn/libtorrent/releases/download/v2.0.11/libtorrent-rasterbar-2.0.11.tar.gz) | `f0db58580f4f29ade6cc40fa4ba80e2c9a70c90265cd77332d3cdec37ecf1e6d` | [BSD](../app/src/main/assets/licenses/libtorrent.txt) |
| LibreSSL 4.4.1 | [Release archive](https://ftp.openbsd.org/pub/OpenBSD/LibreSSL/libressl-4.4.1.tar.gz) | `290cdf1b53c086255dc302f118b98602a444e9ae6d11e9bfdd8c9b1b60aa3a22` | [LibreSSL](../app/src/main/assets/licenses/libressl.txt) |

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

Libtorrent uses LibreSSL’s OpenSSL-compatible SSL and Crypto targets on Android.
The release archive includes source and generated build inputs; CMake/Ninja
compiles it with the Android NDK for each ABI. Encryption and HTTPS tracker
support remain enabled. No separate Make/Perl installation or prebuilt native
bundle is needed on Windows. The app’s HTTP engine continues to use Mbed TLS.
If updating from an older OpenSSL configuration, resync the Gradle project;
if CMake still uses the stale configuration, close Android Studio and remove
only the generated `app/.cxx` directory before syncing again.
On 32-bit Android, LibreSSL reports the platform’s 32-bit `time_t` limitation
for dates beyond January 2038. This does not disable certificate validation.
Use a 64-bit Android ABI for dates beyond that range.
