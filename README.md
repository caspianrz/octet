# Octet

Octet is a minimal Android download manager for direct links and BitTorrent. Paste an HTTP or
HTTPS URL, magnet link, or choose a torrent document and start the download. The download details show live progress,
speed, estimated time remaining, and available actions. Completed, failed, and
cancelled transfers appear in History.

Downloads stage in Octet's private storage and are saved to the chosen public
destination. HTTP pause/resume works for the lifetime of the app process; after
a process restart interrupted HTTP downloads can be retried from the beginning.
BitTorrent uses the native libtorrent backend and its existing recovery logic.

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
- Background execution uses a single Android foreground transfer service. Future milestones include durable HTTP process-death resume and shared protocol bandwidth scheduling.

### Download destination and progress notifications

HTTP and BitTorrent downloads start immediately using the preferred destination
in Settings. On Android 10 (API 29) and later, **Downloads/Octet** is the default;
finished HTTP downloads and the selected files of completed or seeding torrents
are copied into public Downloads using MediaStore. Octet keeps the native staging data private so torrent seeding,
resume and rechecking continue to work. A separate public copy can use additional
disk space. Removing a transfer from Octet does not delete exported public copies;
the torrent's existing delete-files action concerns its private payload only.

Choose a preferred folder in Settings using Android's system folder picker.
The download's Details page also lets you change its own destination while it
is active, without restarting the transfer. Android 8–9 can receive files into
private staging, but need a chosen folder before exporting; Android 11+
restricts selection of certain roots (including the Downloads root), so choose
an allowed folder or use the public Downloads option. Folder access persists
across launches. Each download records its own destination; changing the
preferred folder never reroutes existing transfers. A destination cannot change
once the save stage begins. A failed save does not discard the staged file.
Retry its original destination from download details, or explicitly choose
another destination for that task. Copies already saved are not automatically
re-created if deleted outside Octet. Torrent exports capture the file selection
at first verified completion; subsequent selection changes do not replace
already exported copies. A completed torrent from a pre-export Octet version
may lack its selected-file manifest; Octet does not guess which private files
were selected for those historical entries.

Enable download notifications when prompted after adding a real download or
from Settings. Notifications show actual received bytes and a total when known,
with transfer and save outcomes kept separate; Android 13+ can deny permission
without preventing downloads. The per-download notifications are separate from the aggregate foreground
service notification.

### Background downloading

Real HTTP and BitTorrent transfers (including seeding and saving completed
files) start or resume through a `dataSync` foreground service. The same
native engine continues while you leave Octet, switch apps, swipe its task
from Recents, or lock the screen, subject to Android's power/network policies.
The service holds a CPU wake lock only while needed. Waiting for Wi-Fi
keeps the service eligible to resume automatically without keeping the CPU
awake. A paused or metadata-ready torrent waiting for file selection alone
does not keep the service running; resume/select files in Octet to continue.
The service stops after the last real task and pending file save finish.

Android 13+ does not require notification permission to run a foreground
service; if denied, Android still exposes the service in its active-apps
(Task Manager) UI. Grant permission to see transfer notifications in the
notification shade. Android 15+ limits background `dataSync` foreground
work to a combined six hours per 24-hour period (bringing Octet to the
foreground resets that budget). When Android calls the timeout, Octet stops
its foreground service, suspends unprotected network work and defers file
saving. An interrupted save is rolled back using the existing export
journal and retried after you reopen Octet; staged originals are retained.

A foreground service isn't a guarantee against process termination. Force
stop, Android's Task Manager Stop action, reboot and manufacturer battery
restrictions may interrupt it. Octet does not start itself on boot or
restart a stopped process. HTTP in-process checkpoints do not survive
process death; existing torrent recovery and durable export records are
used when you reopen Octet. Doze and connectivity restrictions may still
delay network activity.

Android documentation: [foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types),
[timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout),
[notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission),
and [user-initiated Stop](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping).
