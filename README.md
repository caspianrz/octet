# Octet

Octet is a minimal Android download manager for direct links and BitTorrent. Version 0.1.0 includes four Compose screens, a persistent simulated queue, a saved appearance preference, and a C++20 engine that reports its version through JNI.

The app can add simulated entries from links or a torrent document selection, pause and requeue them, and remove entries from the list. Sample progress and speeds are static. Transfer settings and destination selection are planned.

## Build

Use an Android Studio release that supports AGP 9.5, or a terminal with a compatible JDK (verified with Temurin 26.0.2.1). Install Android SDK Platform 37.0, Build-Tools 36.0.0, Platform-Tools 37.0.3, NDK 30.0.16248370, and SDK CMake 4.1.2. Set `ANDROID_HOME` or let Android Studio create a local SDK configuration. The first build needs access to Gradle's distribution server and the repositories declared in the build. The app supports Android 8.0 and up on `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. With a supported device or emulator connected, run `./gradlew connectedDebugAndroidTest` to exercise the packaged JNI bridge. The app also shows the engine version in Settings under About.

## Architecture

Compose renders state held by an Android ViewModel. The repository coordinates Room, DataStore, the fake download engine, and the JNI version call. The JNI shared library links a separate C++ core. Future releases will use libcurl for HTTP, HTTPS, and FTP, and libtorrent-rasterbar for BitTorrent. See [the architecture guide](docs/architecture.md) for the persistence, storage, and execution plans.
