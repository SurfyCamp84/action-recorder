# Action Recorder — Android app

Native Kotlin + Jetpack Compose (Material 3) recorder and read-only viewer for the
homelab **Lecture Notes** server. Package: `com.surfy.actionrecorder`.

The app records lectures with the screen off in 5-minute AAC segments, uploads each
segment as soon as it closes (queued offline), and shows the yearly subject documents
(**Výpisky**) plus per-lecture pure notes (**Hodiny**).

---

## 1. Requirements

- JDK 17
- Android SDK: platform `android-35`, build-tools `35.0.0`, platform-tools
- Android Studio (Ladybug or newer) **or** command-line Gradle wrapper (`./gradlew`)
- Device: Android 10+ (minSdk 29, targetSdk/compileSdk 35), tested target is a
  Samsung Galaxy A52 on Android 14 / One UI 6.1

The Gradle wrapper (8.11.1), AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01,
Room 2.6.1, WorkManager 2.10.0, Media3 1.5.1, OkHttp 4.12.0 are pinned in
`build.gradle.kts` / `app/build.gradle.kts`.

### SDK location

Either open `android/` in Android Studio (it writes `local.properties`) or create
`android/local.properties`:

```properties
sdk.dir=/path/to/Android/Sdk
```

Alternatively export `ANDROID_HOME=/path/to/Android/Sdk`.

---

## 2. Build

```bash
cd android
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64   # or your JDK 17
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`.
A copy of the built debug APK is placed at `android/ActionRecorder-debug.apk`.
The copy bundled in this repo is the debug build **v1.0.2 (versionCode 3)**
from 2026-12-26 (38,052,578 bytes / 36.29 MB,
SHA-256 `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`);
it is signed with the Android debug key and intended for personal sideloading.
It includes the seed-subject retry guard, the v0.8.0 hardening fixes (stop/start
race guard, FGS start ordering, idempotent lecture creation via server
`Idempotency-Key`, authenticated connection test, onboarding server/token step,
UTC timestamp parsing, stale-server-link recovery, failed-upload retry, Hodiny
filtering to finished lectures, Keystore fallback handling), and neutral server
URL handling for plain-HTTP LAN / custom HTTPS proxy setups (private/LAN addresses
default to `http://`, public hostnames to `https://`).

### Windows / non-ASCII project paths

AGP 8.7.3 refuses to build when the project path contains non-ASCII characters
(for example `...\Desktop\Kódování\...`). Keep the repo where it is and build
through an ASCII-only directory junction (tested):

```powershell
$link = "$env:LOCALAPPDATA\AndroidTools\ar-android"
New-Item -ItemType Junction -Path $link -Target (Resolve-Path android).Path
cd $link
.\gradlew.bat assembleDebug --no-daemon --console=plain
```

Outputs still land in the real `android/app/build/outputs/apk/debug/`; copy the
APK back to `android/ActionRecorder-debug.apk`. Never run two Gradle builds at
the same time.

Release build (unsigned, minify disabled):

```bash
./gradlew assembleRelease
```

### Building on a small machine (2 cores / 2 GB RAM)

`gradle.properties` is tuned conservatively for small build hosts:
`-Xmx1080m`, Serial GC, `org.gradle.daemon=false`, `workers.max=1`, in-process
Kotlin compilation, no build cache. On a 2 GB machine the first build is slow
(dependency download + Compose compilation) and can be OOM-killed if other heavy
processes run alongside; close them or build on a machine with 4 GB+ RAM.

---

## 3. Install

```bash
adb install -r android/ActionRecorder-debug.apk
# or
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Allow installing unknown apps when sideloading on the phone.

---

## 4. Server setup in the app

1. On the homelab, create/print a device token (shown by the installer or in web **Settings**).
2. Make sure the server is reachable from the phone: on the same LAN use
   `http://192.168.x.x:8000`, or use your own reverse-proxied HTTPS URL
   (e.g. `https://notes.example.com`).
3. Open **Nastavení → Server a device token** (or the onboarding step):
   - **Adresa serveru**: base URL without `/api` (e.g. `https://notes.example.com`
     or `http://192.168.1.50:8000`). If no scheme is typed, private/LAN addresses
     get `http://` and public hostnames get `https://`; trailing `/` and `/api`
     are stripped. Cleartext `http://` is allowed for LAN addresses.
   - **Device token**: sent as `Authorization: Bearer <token>` on every `/api/*`
     call. Stored with `EncryptedSharedPreferences` (Android Keystore
     AES-256-GCM/SIV); never logged (no OkHttp logging interceptor).
4. Tap **Otestovat připojení** — authenticated check of `GET /api/health` +
   `GET /api/subjects` (catches a bad token; does not save). Then tap **Uložit**.

There are **no API keys in the app**; only server URL + device token entered by the
user.

---

## 5. Features

### Onboarding (first launch, reopenable from Settings)
- Microphone permission (`RECORD_AUDIO`)
- Notification permission (`POST_NOTIFICATIONS`, Android 13+)
- Battery optimization exemption request (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
  with fallback to the system battery settings screen)
- Samsung / One UI "Never sleeping apps" guidance and battery settings shortcut
- **Server URL + device token step** (can be skipped and set later): Save, plus an
  authenticated "Otestovat připojení" test (`/api/health` must be `ok` and
  `/api/subjects` must accept the token) that also reads `seed_year` from the server

### Record tab
- **Předmět** picker loaded from `GET /api/subjects`; falls back to the cached list
  or the 14-subject seed list from the school app (2026) when offline
- Year fixed to **2026**
- Optional title and optional bigger theme
- Consent checkbox on first record ("Mám souhlas s nahráváním této přednášky"),
  stored locally in DataStore
- Battery-low warning, permission cards, big record/stop button
- While recording: live timer, input level meter, segment counter, mic-silenced
  warning (`AudioRecordingCallback.isClientSilenced`), low-battery warning
- Starting a recording creates a local lecture (UUID) in Room and immediately tries
  `POST /api/lectures` `{year: 2026, subject_id, theme, title, recorded_at}` in the
  background. Offline, the lecture is created on the server later (subject id is
  re-resolved by name) when the first segment uploads.

### Foreground recording service
- `RecordingService : LifecycleService`, manifest
  `foregroundServiceType="microphone"` (Android 14), started from the visible
  Activity via `startForegroundService`
- Persistent low-importance notification with timer/segment and a **Zastavit**
  action (broadcast → service), partial wake lock, `AudioRecordingCallback`
- `MediaRecorder` AAC **16 kHz mono 32 kbps**, rolling segments (length configurable
  in Settings, default **5 min**). Tries **AAC ADTS** (`.aac`) first; falls back to
  **MPEG_4 / M4A** (16 kHz, then 44.1 kHz) if the device rejects ADTS
- Each closed segment is hashed (SHA-256), stored in Room, and enqueued for upload
  immediately; the next segment starts right away
- On stop: final segment saved, lecture marked complete-requested, last segment
  uploaded, then `POST /api/lectures/{id}/complete`
- Unfinalized-segment recovery: on app start any lecture left in `recording` is
  scanned (orphan `segment-NNN.aac|m4a` files are registered, hashes/sizes/durations
  filled in) and marked **Přerušeno**. The Library shows a banner to **Obnovit a
  odeslat** (queue all segments + complete) or **Zahodit**.
- Permission denial and microphone start failure are handled gracefully (lecture
  marked error, service stops, no crash)

### Upload queue
- `UploadScheduler` enqueues one `OneTimeWorkRequest` per segment
  (`SegmentUploadWorker`) and one `CompleteLectureWorker`, with exponential backoff
  (30 s), network constraint (`CONNECTED`, or `UNMETERED` when **Wi-Fi only** is on),
  and unique work names per lecture/segment
- `PUT /api/lectures/{serverId}/segments/{index}` multipart, field name `file`,
  header `Idempotency-Key`, streaming file body; duplicate upload is success, 4xx
  (except 408/429) is a permanent failure, network/5xx retries
- Lecture creation is serialized with a mutex and uses `Idempotency-Key:
  lecture-<localId>`; the local PK never changes (`serverId` is a separate column)
- Complete worker waits until every segment is `UPLOADED`; `Idempotency-Key:
  complete-<localId>`
- Retry button resets `FAILED` segments and re-enqueues pending uploads

### Library tab
- Merged local + remote (`GET /api/lectures`) lectures, grouped by subject, with
  teacher name and status badges (Nahrává se / Přerušeno / Čeká na odeslání /
  Odesílá se x/y / Zpracovává se / Hotovo / Chyba)
- Per-lecture segment upload progress, error text, quick retry
- Interrupted-recording recovery cards
- Pull-to-refresh

### Lecture detail
- Media3 ExoPlayer playback: local segments played sequentially as a playlist; if
  no local audio exists, streams `GET /api/lectures/{id}/audio` with the bearer
  header; play/pause, seek slider, position/duration
- Header with subject, teacher, theme, date, status, error, segment stats
- Retry upload, delete local recording, "Znovu zpracovat" (`POST
  /api/lectures/{id}/reprocess`) when the server reports an error
- Tabs: **Výpisky** (`GET /api/lectures/{id}/notes` — pure per-lecture notes only:
  metadata + sections/bullets, no summary/exam) with **DOCX** download/open
  (`GET /api/lectures/{id}/notes.docx`), and **Přepis** (`GET
  /api/lectures/{id}/transcript` — timestamped segments, falls back to full text)
- Error/retry: a finished-but-server-errored lecture offers **Znovu zpracovat**
  (`POST /api/lectures/{id}/reprocess`); if the server no longer knows a stale
  lecture id (404), the app clears the link and re-uploads all segments to recreate it
- Status polling every 5 s while processing; refreshes notes/transcript when done
- Downloaded files are written to `cacheDir/downloads/` and opened via FileProvider
  in an external viewer (fallback share sheet)

### Notes tab (two tabs)
- **Výpisky**: yearly subject documents from `GET /api/documents?year=2026`, opening
  `GET /api/documents/{id}` (`{year, subject, themes:[{theme, sections, summary,
  exam:{will,wont}}]}`). Each theme renders pure notes, then **Shrnutí**, then
  **K testu** (Bude u testu / Nebude u testu) at the end. Download/open PDF and DOCX
  via `GET /api/documents/{id}/download?format=pdf|docx`.
- **Hodiny**: per-subject chronological lecture list built from `/api/lectures`
  (newest first). Opening a lecture shows **only** that lecture's per-lecture pure
  notes (title/date/theme + sections/bullets) from `GET /api/lectures/{id}/notes` —
  the `LectureNotesDto` model has no summary/exam/merged fields, so exam or merged
  theme content cannot leak in. A prominent **Předchozí hodina** shortcut opens the
  chronologically previous lecture of the same subject (plus a "novější hodina"
  link and per-lecture DOCX download).

### Settings tab
- Server URL, device token (password field), save; **Otestovat připojení** tests the
  current fields without saving (authenticated `/api/subjects` + `/api/health`,
  fails on `degraded`), so a wrong token is caught before recording
- Explicit **Uložit** / **Odeslat vše** retries previously failed segments; URL
  normalization strips trailing `/` and `/api`
- Wi-Fi-only uploads, segment length (1 / 2 / 5 / 10 min, default 5)
- Permission and battery-optimization status rows with action buttons, Samsung
  guidance, link to system battery settings
- Subjects count + refresh, pending segment count + "Odeslat vše", reopen onboarding

---

## 6. Architecture

```
app/src/main/java/com/surfy/actionrecorder/
  ActionRecorderApp.kt          Application + manual AppContainer (Room, settings, API, repo)
  data/
    Models.kt                   Plain DTOs (subjects, lectures, notes, year doc, transcript…)
    JsonUtil.kt                 Tolerant kotlinx.serialization JSON tree parsing
    ApiClient.kt                OkHttp client, bearer auth, multipart upload, streaming downloads
    SettingsRepository.kt       EncryptedSharedPreferences (URL/token) + DataStore (prefs)
    AppRepository.kt            Sync, merge, upload orchestration, recovery, offline cache
    db/Entities.kt, Daos.kt, AppDatabase.kt   Room schema (lectures, segments, subjects, cache)
  recording/
    RecordingService.kt         LifecycleService FGS, MediaRecorder segments, wake lock, notification
    RecordingStateHolder.kt     StateFlow shared with Compose UI
  upload/
    UploadScheduler.kt          WorkManager enqueue helpers with constraints/backoff
    Workers.kt                  SegmentUploadWorker + CompleteLectureWorker
  util/Utils.kt                 Formatting, SHA-256, network check, FileOpener, notifications
  ui/
    MainActivity.kt             Single Activity, edge-to-edge, NavHost + bottom navigation
    ViewModelFactory.kt         Manual ViewModel factory
    theme/Theme.kt              Material 3 light/dark color schemes
    components/Common.kt        Status badges, notes renderers, permission/battery helpers
    screens/                    Onboarding, Record, Library, LectureDetail, Notes (Výpisky/Hodiny),
                                HodinyLecture, Settings + their ViewModels
```

### Local data (Room `action-recorder.db`)
- `lectures`: local UUID PK, `serverId`, year, subject, teacher, theme, title,
  `recordedAt` (ISO-8601), duration, local/server status, error, `remote`,
  `completeRequested`, `completeSent`
- `segments`: lectureId, index (unique per lecture), file path/name, format
  (`aac`/`m4a`), duration, size, SHA-256, upload state (`PENDING`/`UPLOADED`/
  `FAILED`), attempts, last error
- `subjects`: cached server subjects or seed list (`seed-*` rows are replaced when
  the server list arrives)
- `cache`: raw JSON cache for `/api/documents`, `/api/documents/{id}`,
  `/api/lectures/{id}/notes`, `/api/lectures/{id}/transcript` so the last fetched
  data stays readable offline

Segment files live in `filesDir/recordings/<localLectureId>/segment-NNN.aac|m4a`.

### API calls used
| Method | Path | Where |
|---|---|---|
| GET | `/api/health` | Settings connection test |
| GET | `/api/subjects` | Record picker / sync / subject id resolution |
| POST | `/api/lectures` | Lecture creation (idempotent) |
| GET | `/api/lectures` | Library + Hodiny list |
| GET | `/api/lectures/{id}` | Detail polling |
| PUT | `/api/lectures/{id}/segments/{index}` | Segment upload (multipart `file`) |
| POST | `/api/lectures/{id}/complete` | Completion after all segments uploaded |
| POST | `/api/lectures/{id}/reprocess` | "Znovu zpracovat" on server error |
| GET | `/api/lectures/{id}/transcript` | Transcript tab |
| GET | `/api/lectures/{id}/notes` | Per-lecture pure notes |
| GET | `/api/lectures/{id}/notes.docx` | Per-lecture DOCX download |
| GET | `/api/lectures/{id}/audio` | Remote playback fallback (bearer header) |
| GET | `/api/documents?year=2026` | Výpisky document list |
| GET | `/api/documents/{id}` | Yearly document JSON |
| GET | `/api/documents/{id}/download?format=pdf\|docx` | PDF/DOCX download |

All `/api/*` requests except `/api/health` require a non-blank device token; the
client fails fast with a Czech message when the URL/token is missing.

---

## 7. Limitations / notes

- **No emulator/device in the build environment**: the APK is compiled, signed,
  and packaged but not runtime-tested on a phone. Real-device verification (2-hour
  screen-off, Doze, calls, ADTS support on the Galaxy A52, upload queue) is still
  required.
- **Hardening pass (v1.0.1):** stop/start race fixed with a `stopping` UI state and
  save mutex; FGS always calls `startForeground` before early exits; unexpected
  service destroy marks the lecture interrupted; double-tap Start blocked; retry
  dead ends fixed (server error → reprocess, zero-segment keeps error); explicit
  Save/"Odeslat vše" retries failed segments; stale `serverId` 404 resets and
  re-uploads; server timestamps without offset parsed as UTC; remote `duration=0`
  no longer overwrites local duration; seed year comes from `/api/health`; Hodiny
  lists/siblings include only done lectures; document load race fixed; Keystore
  invalidation falls back to app-private prefs instead of crashing saves.
- **ADTS fallback**: if a device rejects `AAC_ADTS`, segments become `.m4a`
  (`MPEG_4`). If the process is killed mid-segment, an unfinalized M4A may lack its
  index/moov atom and be unplayable; ADTS is crash-safe. Recovery registers the
  file and uploads it regardless — the server can decide.
- **Playback** of local recordings plays segments back-to-back as an ExoPlayer
  playlist; there is a tiny gap at segment boundaries. Remote-only lectures stream
  `/api/lectures/{id}/audio` (requires server connectivity).
- **Offline cache** is last-fetched raw JSON per document/lecture; there is no full
  offline library, search, or note editing (per PLAN non-goals).
- **Opening PDF/DOCX** relies on an installed viewer app (share sheet fallback);
  files are stored in the app cache `downloads/` directory.
- **Remote lectures** fetched from `/api/lectures` cannot be deleted from the app
  (only local recordings can). Deleting a local recording removes its files, DB
  rows, and cancels its queued WorkManager jobs.
- **Cleartext HTTP** is enabled (`usesCleartextTraffic="true"`) so direct LAN
  `http://<lxc-ip>:8000` URLs work; use your reverse-proxied HTTPS URL when possible.
- **Token storage**: `EncryptedSharedPreferences` (security-crypto 1.1.0). If the
  Keystore is unavailable, the app falls back to app-private SharedPreferences so
  recording still works (no crash).
- **`kotlinx.serialization`** is used only for its JSON tree API; no serialization
  compiler plugin is applied.
- **WorkManager** uses the default initializer; workers read dependencies from
  `ActionRecorderApp.container`.
- The app is Czech-language UI throughout (matching the product target).

---

## 8. Build environment and result for the bundled APK

- **Current bundled APK:** **v1.0.2 (versionCode 3)** rebuilt 2026-12-26 on the
  Ubuntu 24.04 build VM (2 vCPU / 2 GB, JDK 17.0.21.1, Android SDK
  `/opt/android-sdk` platform 35 / build-tools 35.0.0) with
  `./gradlew assembleDebug --no-daemon --console=plain --max-workers=1` →
  `BUILD SUCCESSFUL` in 1m02s (incremental), no Kotlin errors (deprecation/opt-in
  warnings only). Size 38,052,578 bytes / 36.29 MB, SHA-256
  `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`,
  package `com.surfy.actionrecorder` 1.0.2 (3), minSdk 29 / targetSdk 35,
  debug-signed (v2), permissions/launcher verified with `aapt2`/`apksigner`.
- **Initial v1.0.0 build:** 2026-12-22 on the main PC — Windows 11 Pro
  10.0.26200, 12 logical cores, 32 GB RAM
- **JDK:** Eclipse Temurin OpenJDK 17.0.21.1+2
  (`%USERPROFILE%\.jdks\jdk-17.0.21.1+2`)
- **Android SDK:** `%LOCALAPPDATA%\Android\Sdk` with `platform-tools`,
  `platforms;android-35`, `build-tools;35.0.0` (AGP also resolved
  `build-tools;34.0.0`)
- **Gradle:** 8.11.1 wrapper, AGP 8.7.3, Kotlin 2.0.21, KSP 2.0.21-1.0.28
- **Command:** `gradlew.bat assembleDebug --no-daemon --console=plain` run from
  an ASCII-only directory junction to `android/` (the repo path contains
  `Kódování`, which AGP rejects)
- **Result:** `BUILD SUCCESSFUL` — clean first build in 3m35s (38 tasks), then a
  56s incremental rebuild after merging the `AppRepository.kt` seed-subject
  retry guard; no Kotlin compile errors — only deprecation/opt-in warnings
  (`EncryptedSharedPreferences` / `MasterKey`, `Icons.Filled.*` → AutoMirrored,
  `ExperimentalCoroutinesApi` opt-in in ViewModels)
- **APK:** `android/ActionRecorder-debug.apk` (copy of
  `android/app/build/outputs/apk/debug/app-debug.apk`)
  - Initial v1.0.0: 38,164,164 bytes (36.40 MB), SHA-256
    `D6FE1F50A513F92D19976568D352B60257A2FD9427F9F2C73EBD4FD14F063DB9`,
    package `com.surfy.actionrecorder`, versionCode 1, versionName 1.0.0
  - v1.0.1: 38,745,852 bytes (36.95 MB), SHA-256
    `c91978537dacc14451c9705c1a5c31b8ee58b35b82470b7b8ea018de9a5bf802`,
    versionCode 2, versionName 1.0.1
  - Current v1.0.2: 38,052,578 bytes / 36.29 MB, SHA-256
    `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`, versionCode 3,
    versionName 1.0.2
  - SDK: minSdk 29, targetSdk 35, compileSdk 35
  - Launchable activity: `com.surfy.actionrecorder.ui.MainActivity`
  - Signature: APK Signature Scheme v2, Android Debug certificate
  - Permissions: `RECORD_AUDIO`, `FOREGROUND_SERVICE`,
    `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `INTERNET`,
    `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
    plus WorkManager's merged `RECEIVE_BOOT_COMPLETED` and the app's
    `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`
  - Native libs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` (from AndroidX
    libraries)
- **Not runtime-tested** on a device or emulator yet.
