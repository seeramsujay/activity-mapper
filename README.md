<p align="center">
  <img src="assets/logo.svg" alt="TurnBack logo" width="120" height="120" />
</p>

<h1 align="center">TurnBack</h1>

<p align="center">
  A privacy-first, fully offline GPS activity recorder with an out-and-back "turn around now" alarm,
  and serverless, end-to-end encrypted group tracking.
</p>

TurnBack is a native Android app written in Kotlin and Jetpack Compose (Material 3). There is no account, no cloud and
no tracking: your tracks live on your phone as standard GPX files plus a local database.

## Features

### Recording that survives the real world

- **Foreground GPS service** with a partial wake lock, so recording continues with the screen off.
- **Crash-proof write-ahead log:** every fix is appended to disk with a CRC-32 checksum. If the app is killed or the
  battery dies, the next launch offers to recover the session.
- **GPS health banner:** missing permission, GPS switched off, searching for a fix and weak signal are all shown,
  never silently ignored.
- **Record profiles and filters** (Settings): sampling interval, accuracy tolerance, minimum distance, and optional
  speed/jump sanity filters. Stationary jitter is kept out of your moving time.
- Activity types: run, hike, cycle, walk and car. Optional haptic and audio alerts.

### Out-and-back turn-around alarm

Set how long you want to be out in total. TurnBack computes when to turn around so the slower return leg still fits:

```text
T_outbound = T_total / (1 + (1 + buffer) x fatigue)
```

The fatigue factor and safety buffer are configurable. The alarm fires once, even with the screen off.

### Maps

- OpenStreetMap, topographic, dark and humanitarian layers, with offline tile download for a region.
- Live track, "follow me" that stops when you pan away (Recenter to resume), course-up or north-up.
- Ghost track: overlay a previous activity to race your past self.
- Waypoints with categories and a one-tap water-stop marker.

### Library and analysis

- Saved activities with route map, elevation profile and per-kilometre splits.
- **GPX import and export:** open a `.gpx` from any app, or use the import button in the library. Multi-segment files
  are handled correctly (gaps between segments never count as distance or climbing).
- Metric or imperial units, light, dark, system and OLED themes.

### Group tracking (no server)

Host a group or join one by QR code or invite link and see everyone live on the map:

- Teammate markers with breadcrumb trails, distance and speed.
- **Gap alert** when someone falls behind more than a distance you choose.
- One-tap messages (regroup, water, sprint, hazard, SOS) and shared pins that appear on every map.
- Works over the same Wi-Fi or phone hotspot automatically. Across networks, the host's invite carries its public
  address (found with STUN); if a carrier blocks the return path, scan a teammate's code to open it.
- Everything is encrypted with AES-256-GCM using a key that only exists in the invite. Anyone holding the invite can
  join, so share it only with people you trust. Invite links look like `turnback://mesh?...`.
- The protocol is wire-compatible with the earlier Flutter build of this project.

## Install

Download the APK for your device from the project's Releases page, or from the `turnback-debug-apk` artifact of the
latest successful CI run. Allow installing from unknown sources if prompted.

Permissions: precise location (recording), notifications (the recording notification), and optionally the camera
(only to scan a group QR code). Internet is used solely for map tiles and STUN.

## Development

Builds, linting and tests run on GitHub Actions, not locally. Every pull request is checked by:

| Check | What it does |
| --- | --- |
| Kotlin Linter and Test | ktlint, JVM unit tests, and a debug APK uploaded as an artifact |
| MegaLinter | Secrets, workflow and config validity, links, shell and YAML hygiene |
| CodeQL, GitGuardian | Static analysis and secret scanning |
| CodeRabbit | Automated code review (see `.coderabbit.yaml`) |

Project layout:

```text
app/src/main/java/org/opensource/tracker/
  data/        Room database, GPX import/export, write-ahead log, offline maps, settings, group mesh
  domain/      Track model, statistics, the turn-back engine
  service/     Foreground recording service
  ui/          Compose screens: map, library, detail, settings, group sheet
```

See `AGENTS.md` for contributor conventions.

## Flutter app (`lib/`)

The Flutter version of TurnBack (Android and iOS) is still in this repository.

### 🧪 Tests

Run the whole suite (no device needed; database tests use a real SQLite engine via `sqflite_common_ffi`):

```bash
flutter test
```

| Suite | Covers |
|---|---|
| `test/session_control_service_test.dart` | Turn-back formula, pause/resume, continue/reset countdown, alarm de-duplication, crash recovery (mocked native channel) |
| `test/db_service_test.dart` | Schema, foreign-key cascades, atomic clone/merge, turn-back flag, distance cache, legacy-DB migration |
| `test/track_formats_test.dart` | GPX/TCX/KML well-formedness (parsed with `package:xml`), TCX units and sport, GeoJSON, CSV, elevation gain, tile cache keys |
| `test/colab_p2p_test.dart` | AES-256-GCM mesh encryption (nonce reuse, tamper detection), URI handshake, models |
| `test/turnback_math_test.dart` | RDP decimation, hysteresis, reference-route navigation (out-and-back matching, jitter-free cues, off-route) |
| `test/units_and_cache_test.dart` | Metric / imperial formatting, legacy tile-cache migration, mesh QR rendezvous guard |
| `test/adaptive_pacing_test.dart`, `test/future_features_test.dart` | Pacing, Kalman / Savitzky-Golay, BLE parsers |
| `test/track_magic_sheet_test.dart`, `test/strava_relive_test.dart` | Feed card & action sheet widgets, Strava (no credentials ⇒ explicit failure), Relive GPX |
| `test/distance_filter_test.dart`, `test/return_path_test.dart` | Drift-filtered distance shared by HUD / history / native, return-leg distance to start |

CI (`.github/workflows/flutter-ci.yml`) runs `flutter analyze`, `flutter test` and a debug APK build of both flavors on every push and pull request.

---

### 📍 Platform & Feature Status

| Feature | Android | iOS |
|---|---|---|
| Recording, background tracking, turn-back alarm | ✅ Native foreground service | ✅ CoreLocation background mode (alarm via sound, haptic and local notification) |
| Crash / kill recovery | ✅ START_STICKY restart | ✅ Resumed by the HUD on reopen |
| Exports (GPX, TCX, KML, GeoJSON, CSV, ZIP) | ✅ Share sheet + Downloads/TurnBack | ✅ Share sheet + Save to Files |
| Strava | ✅ Save TCX, then upload at strava.com (no direct API upload: it needs a server-held OAuth secret) | ✅ Same |
| Heart rate / cadence sensors (BLE) | ⚠️ Demo data only; Bluetooth pairing not implemented yet | ⚠️ Same |
| Music control from the HUD, 30 Hz display cap | ✅ | ❌ No public iOS API |
| Group mesh (colab) | ✅ `--flavor colab -t lib/main_colab.dart` | ❌ iOS builds use `lib/main.dart` (offline) |

---

### 📦 Build Instructions

#### Android APKs (two flavors)
Run `scripts/setup_development.sh` once (installs/locates Flutter and the Android SDK), then:
```bash
# Strict offline tracker
flutter build apk --debug --flavor offline -t lib/main_offline.dart
# Offline tracker + LAN/hotspot group mesh + Strava hand-off
flutter build apk --debug --flavor colab -t lib/main_colab.dart
```
Android builds always need `--flavor`; for a debug run use `flutter run --flavor offline -t lib/main_offline.dart`. (A Flutter-level `default-flavor` is not set because iOS has no flavors.)
Outputs: `build/app/outputs/flutter-apk/app-offline-debug.apk` and `app-colab-debug.apk`.

For a signed release build, create a keystore and `android/key.properties` (both git-ignored):
```properties
storeFile=/absolute/path/to/turnback-release.jks
storePassword=...
keyAlias=turnback
keyPassword=...
```
then `flutter build apk --release --flavor offline -t lib/main_offline.dart`. Without `key.properties`, release builds fall back to the debug key (fine for testing, not for publishing).

#### Group mesh connectivity (colab flavor)
Teammates on the same Wi-Fi or phone hotspot find each other automatically. Over mobile data, the host's QR carries its public endpoint (STUN); if a carrier NAT blocks the return path, the host taps **Scan a teammate's QR** on the joiner's phone to open it. All mesh packets are AES-256-GCM encrypted with the session key from the QR.

---

### 🤖 Headless Automation API (Tasker / Automation)

Control the application headlessly via Android Broadcast Intents:

| Action Intent | Intent Extras | Description |
|---|---|---|
| `org.opensource.tracker.START_ACTIVITY` | `duration_mins: int` (or `target_duration: int` seconds), `safety_buffer: double` (%), `activity_type: string` | Starts background tracking (ignored if a session is already active or paused) |
| `org.opensource.tracker.STOP_ACTIVITY` | None | Stops tracking and marks the session completed |
| `org.opensource.tracker.GET_CURRENT_STATS` | None | Replies with an `org.opensource.tracker.STATS_REPLY` broadcast: `is_running`, `session_id`, `elapsed_seconds`, `distance_km`, `points_logged`, `target_duration`, `safety_buffer` |

> Android 12+ only allows starting the tracking service from the background when TurnBack is exempt from battery optimisation (the app asks for this exemption).

## License

GNU Affero General Public License v3.0. See `LICENSE`.

Created by Sujay Seeram.
