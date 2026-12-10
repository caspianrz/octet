# Octet architecture

## Android and native boundaries

Compose reads immutable ViewModel state and sends user actions back to the ViewModel. The application creates a single repository with Room, DataStore, and a download engine. Kotlin owns the Android lifecycle, persistence, permissions, notifications, background execution, and storage integration. C++ will own protocol sessions, transfer scheduling, segmentation, bandwidth management, and protocol resume state.

The simulated engine implements queue state transitions in Kotlin. The version call goes through `NativeEngine.version()`, which loads `liboctet.so` and returns the build version from `octet::Engine`. The ViewModel requests it through the repository on an I/O dispatcher. CMake builds `octet_core` as a static library and links it into `octet`, the shared library containing JNI. Future JNI calls should pass stable download IDs and small value objects or event batches. Keep native lifetimes inside C++ using RAII.

## Persistence

Room stores download descriptions, state, sizes, counters, speeds, and creation timestamps. A transaction writes the demo entries and initialization marker together so deleted entries stay deleted. Pause and resume use transactional read–modify–write operations. Keep exported Room schemas under version control and ship migrations when the schema changes. DataStore holds app preferences, starting with appearance. For real transfers, use Room for user-visible metadata and checkpoints. Store backend resume blobs separately in app-private storage and reconcile them with Room and the actual output on startup.

## Protocol dependencies

Build pinned versions of libcurl and libtorrent-rasterbar for all supported Android ABIs. Record upstream licenses and build inputs in `third_party/`. Link the dependencies privately into their backend targets and keep third-party types out of public engine headers. Define the curl TLS and certificate trust configuration explicitly. Use libtorrent's session and alert APIs for torrent events and fast-resume snapshots. Validate ELF and APK alignment for 16 KB page sizes whenever a native dependency changes.

## Background transfers and scoped storage

A future Android execution component should own the engine while transfers run outside the visible activity. Evaluate user-initiated data transfer jobs on supported Android versions and use a foreground service where appropriate under the target SDK and platform rules. Handle cancellation, notification actions, and process death through the repository, with durable checkpoints. Use WorkManager for deferred maintenance and retry work that fits its scheduling constraints.

Use the Storage Access Framework for user-selected destinations and torrent documents. Persist URI grants when a transfer must survive process death. Open streams or file descriptors with ContentResolver and define descriptor ownership at the JNI boundary. Some providers offer non-seekable streams, so operations that need random access may need app-private staging and a final copy. The demo records torrent document URIs as metadata only and never reads torrent contents.
