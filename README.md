# usageDirectPlus

A hardened, streamlined fork of [usageDirect](https://codeberg.org/fynngodau/usageDirect) designed for reliable multi-year personal screen-time logging, detailed session intervals, screen/unlock event tracking, and verified periodic SQLite backups.

## Highlights

- **Single unified persistent app** — streamlined 100% Kotlin codebase targeting SDK 34 (min SDK 26)
- **Room v10 SQLite database (forever retention)** — normalized app IDs, composite primary keys, full migration chain `v1 → v10`, zero automatic data pruning
- **Reliable WorkManager background sync** — runs every 3 hours (`UsageSyncWorker`) with `BootReceiver` recovery across reboots, app updates, and timezone/clock changes, plus Direct-Boot & Usage Access permission guards
- **WAL-safe, atomic, integrity-verified exports** — creates a `VACUUM INTO` (API 30+) or WAL-checkpointed snapshot, verifies SQLite magic header and `PRAGMA quick_check == "ok"`, supports optional GZIP compression, collision-safe timestamps, atomic fixed-filename swaps, exponential retry on transient I/O errors, and failure alert notifications
- **Background & Backup Health Card** — in-app ColorOS/Android battery-optimization status, one-tap exemption & App Info shortcuts, database diagnostics, and manual Sync Now / Export Now actions
- **Full-history charts & timelines** — daily stacked bars, condensed long-term bars, weekly weekday averages, recent clock pie charts, full-history `UsageTimelineChart` (backed by `usageIntervals`), and `UnlockTimelineChart`

## Database Schema (v10)

All historical rows are retained indefinitely:

- **`apps`** (`id` PK, `applicationId` UNIQUE) — normalized package name dictionary
- **`usageStats`** (`day`, `appId` PK, `timeUsed`, `hidden`) — daily aggregate foreground time per app (cross-midnight intervals clamped strictly to each day)
- **`usageIntervals`** (`beginTime`, `appId` PK, `endTime`) — raw per-session foreground intervals
- **`screenEvents`** (`timestamp`, `eventType` composite PK) — `15=SCREEN_ON`, `16=SCREEN_OFF`, `17=KEYGUARD_SHOWN`, `18=KEYGUARD_HIDDEN`
- **`lastUsed`** (`appId` PK, `lastUsed`) — monotonic last-used timestamp per app
- **`colors`** (`appId` PK, `color`, `priority`) — user-assigned app colors and chart sort priority

## Building & Testing

```bash
# Run JVM unit tests
./gradlew :Application:testDebugUnitTest

# Build Debug and Release (R8-minified) APKs
./gradlew :Application:assembleDebug :Application:assembleRelease
```

APK outputs:
- `Application/build/outputs/apk/debug/`
- `Application/build/outputs/apk/release/`

### Requirements
- JDK 17+
- Android SDK with `compileSdk = 34`
- Gradle 8.4+ (wrapper included)

## License

GNU General Public License v3.0 or later — forked from [usageDirect](https://codeberg.org/fynngodau/usageDirect) by Fynn Godau and AOSP [AppUsageStatistics](https://github.com/googlesamples/android-AppUsageStatistics).
