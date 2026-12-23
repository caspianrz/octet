# Octet

Octet is a minimal Android download manager for direct links. Paste an HTTP or
HTTPS URL and choose **Start download**. The download details show live progress,
speed, estimated time remaining, and available actions. Completed, failed, and
cancelled transfers appear in History.

Downloads are saved in Octet's internal app storage. Pause and resume work for
the lifetime of the app process. After a process restart, interrupted downloads
can be retried from the beginning. Magnet links and torrent documents create
clearly labelled simulated entries.

## Build

Use an Android Studio release that supports AGP 9.5, or a terminal with a compatible JDK (verified with Temurin 26.0.2.1). Install Android SDK Platform 37.0, Build-Tools 36.0.0, Platform-Tools 37.0.3, NDK 30.0.16248370, and SDK CMake 4.1.2. Set `ANDROID_HOME` or let Android Studio create a local SDK configuration. The first build needs access to Gradle's distribution server, the repositories declared in the build, and the pinned native archives. The app supports Android 8.0 and up on `arm64-v8a`, `armeabi-v7a`, and `x86_64`. See [native dependency setup](third_party/README.md). All Android native dependencies build from source through CMake/Ninja; no separate GNU Make or Perl installation or prebuilt crypto bundle is needed. On Windows, run `gradlew.bat` in place of `./gradlew`, or simply sync and build in Android Studio.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. With a supported device or emulator connected, run `./gradlew connectedDebugAndroidTest` to exercise the packaged JNI bridge.

The native tests use a local HTTP server and a deterministic fixture. They require a C++20 toolchain, CMake, libcurl 8.13 or later with development headers, and Python 3.

```sh
cmake -S app/src/main/cpp/engine -B /tmp/octet-engine
cmake --build /tmp/octet-engine
ctest --test-dir /tmp/octet-engine --output-on-failure
```

## Architecture and roadmap

Compose renders ViewModel state. The repository coordinates Room, DataStore and
an application-owned C++20 transfer worker through JNI. The worker uses libcurl
for HTTP/HTTPS, with concurrent downloads and validated byte ranges. See
[the architecture guide](docs/architecture.md).

- The Android foundation, JNI bridge and HTTP/HTTPS engine are implemented.
- Phase 4 introduces a libtorrent session, magnet and torrent metadata, and torrent tasks in the existing transfer model.
- Later milestones cover background execution, durable pause and resume, shared protocol bandwidth scheduling, and export through Android's Storage Access Framework.
