# Octet architecture

## Android and native boundaries

Compose reads immutable ViewModel state and sends actions to the ViewModel.
`OctetApplication` creates one repository and native adapter. The repository
serializes Room and engine operations on an I/O dispatcher. It collects
coalesced native snapshots about four times per second while transfers are
tracked, saves them in Room, and exposes Room's flow to the UI. Kotlin formats
bytes, rates and elapsed time. The adapter sends stable task IDs and batches of
UTF-8 values across JNI. Native calls hold a shared engine reference while they
run. The engine lifetime is independent of activities and Compose.

CMake builds `octet_core` as a static library and links it into `octet`, the shared
library containing JNI. Curl handles and TLS types stay private to the HTTP
implementation. Gradle builds the same dependencies for arm64-v8a, armeabi-v7a
and x86_64. Verify APK ZIP alignment and each shared library's ELF load segment
alignment when those dependencies or packaging change.

## Native transfers

One native worker owns the libcurl multi handle, easy handles and files. Client
operations enqueue commands and wake `curl_multi_poll`. The worker dispatches
commands, drives I/O with `curl_multi_perform` and consumes completion messages.
Only the worker adds or removes easy handles. Easy handles detach before
destruction. Curl global initialization remains valid for the lifetime of every
worker and multi handle. Shutdown stops the queue, joins the worker and cleans
staging files. File operations, including positional writes and final sync, run on
the engine worker.

Tasks start in a FIFO queue. A range probe enters Resolving and a body transfer
enters Downloading. Transient errors can move tasks to Retrying. Downloading
moves through Finalizing to Completed after validating output. Failures produce
structured error codes and, when available, an HTTP status. Pending transfers
can move to Paused or Cancelled. Resume queues a paused task and Retry queues a
failed task. Completed and cancelled tasks remain in Android history. The
default scheduler starts up to three tasks and twelve HTTP requests. Each task
uses at most four requests by default. Curl receives an optional per-task rate
limit divided across the planned requests. Limits are configurable in the native
API. Shared HTTP and BitTorrent bandwidth scheduling and preference controls
are future work. The packaged curl build uses HTTP/1.x over cleartext or TLS.

## HTTP discovery, segmentation and retries

The default engine first sends a GET for byte zero and stops the body at the
first callback. It checks status, Content-Range, encoding, and response validators.
The request and result metadata include the effective URL, status, content type,
Content-Disposition, ETag and Last-Modified. One stream handles servers that
ignore ranges, small files, empty files, and responses without a reliable
validator. Indeterminate transfers keep their total size unknown until completion.
An interrupted close-delimited response has no declared length to compare
against if the server closes cleanly.

Segmented transfers use contiguous, disjoint inclusive ranges with a 1 MiB
minimum planned segment size. The worker validates the returned range, total,
validator and byte count before finalization. Downloads request identity
encoding. Octet keeps offsets and validators in a versioned in-memory
checkpoint. Pausing detaches requests and keeps staging data. Resume requests
the missing ranges with `If-Range` using a strong ETag or a Last-Modified date
that satisfies the HTTP strong validation rule. If a response ignores the range
or the file changes, Octet discards incompatible bytes and restarts as a single
stream. A small or single-stream response may also resume this way when its
length and validator are known.

Network interruptions and selected HTTP statuses, including 408, 429, 500, 502,
503 and 504, retry with bounded exponential delay and jitter. Retry-After can
provide a delay up to 24 hours. Successful segments retain their bytes when
another segment needs a retry. Rates use a monotonic clock and an exponential
moving average. The engine publishes error and state transitions as they
occur and samples active progress approximately every 250 ms.

## Storage, security and persistence

Downloads stage in an exclusively created directory under app-internal storage.
The worker sanitizes filenames, writes with 64-bit positional offsets and checks
for short writes, storage exhaustion and coverage. It syncs the completed file,
then checks for a destination collision and atomically renames it inside the
transfer's exclusive directory. Cancelling removes incomplete files. Android
records the completed path in Room. The details screen's Remove action removes
the record and any staging data. Completed files remain in app storage.

The engine limits requests and redirects to HTTP and HTTPS, rejects embedded
URL credentials and HTTPS downgrades, and clears custom request headers on
redirects. TLS enables certificate and hostname checks using system anchors
from Android's Conscrypt APEX or legacy system CA directory. App-added and
user-added Android CA stores are outside this integration. Downloaded files are
never executed. See [native dependency notices](../third_party/README.md).

Room stores download descriptions, state, sizes, counters, speeds, errors,
completed paths and timestamps. Schema 2 adds nullable error and path columns
with an automatic migration. Legacy sample entries retain their simulated label.
DataStore holds the appearance preference. The app records transfers interrupted
by a process restart as failed and discards stale staging files when initializing
the next HTTP transfer. Session-local checkpoints do not survive process death.
Android content URIs remain Android-owned and are never interpreted as native paths.

## Foreground transfer lifecycle

`ForegroundTransfers` coordinates a single `TransferService` from the visible
Activity/ViewModel. User commands reserve a foreground lease and wait until the
service is promoted before starting native work. Repository state includes
short native-command reservations because the native worker accepts asynchronous
commands before publishing their new state. This prevents a service idle-stop
between Resume/Retry and the first native update. Recovery starts the service
only for actual unfinished work, rather than every app launch.

The service observes work directly from the repository's serialized database
snapshot, not from an Activity collector. A `dataSync` foreground notification
is mandatory even when per-download notification permission is denied. Queued,
active, retrying, checking, saving, Wi-Fi-waiting and seeding work retains the
service; paused, cancelled, failed, completed/saved and waiting-for-file-choice
tasks alone do not. A bounded renewed partial wake lock is used for transfers,
native command startup and file saves, and released when only waiting or idle.

The repository only allows network and export work when an Activity is visible
or the service is foreground. The engine's existing network-policy command
suspends HTTP requests and the libtorrent session without losing in-process
checkpoints. Android 15+ invokes `onTimeout` after the app's dataSync background
budget; the service immediately leaves foreground/stops and revokes its lease.
Exports check that lease between copy chunks and roll back partial destination
entries via the durable journal, leaving the export pending for the next
visible session. No boot receiver, automatic process restart or new job library
is used. Android can still stop the process, and existing HTTP restart behavior
is unchanged.

### Device verification checklist

- Start a throttled HTTP download and a legal torrent; Home, lock the screen,
  and swipe the task from Recents. Verify file bytes continue increasing and
  the aggregate service remains active. Open Octet from its notification.
- Pause the last transfer; the service and wake lock should disappear after
  the worker reports Paused. Resume and confirm the same transfer continues.
- Enable Wi-Fi-only, disconnect/reconnect Wi-Fi while in the background;
  verify waiting and automatic resume while the service is active.
- Complete a download while backgrounded; verify its exported file contents,
  per-transfer completion notice, and service exit when all work is idle.
  Test a custom persisted folder, paused transfers, and notification denial.
- Verify large export suspension: on Android 15+ a debug device can shorten
  the foreground-service timeout via the official Android FGS timeout testing
  instructions. Confirm Octet stops the service, retains staging, and resumes
  when reopened instead of crashing or leaving incomplete public files.
- Test Task Manager Stop / force-stop: a service must not restart itself.

The host tests exercise the work classification and pending native command
reservations. The Android instrumentation exporter test checks rollback on
suspension and retry. A real device/emulator is required to verify system
foreground lifecycle, actual screen-off behavior and timeout delivery.

## Phase 4

Add a separate libtorrent session backend using native ownership and batched
alerts. Map torrent progress, upload rates, checking and seeding into the
existing task model. Keep Android URI grants and document reads in Kotlin and
validate the libtorrent build and its dependencies across the three ABIs.
