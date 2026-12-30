# Changelog

## [0.10.0] - 2026-12-30

### Added

- restore history from an exported backup
- status card for syncs, backups, permissions and battery settings
- read each backup after writing it, and warn when one fails
- run the tests on Android 8 and Android 16 emulators

### Fixed

- count a session in full when the app is open during a sync or at midnight, and repair the last ten days on first start
- count sessions that follow a crashed screen of the same app
- ask for permission to show backup alerts, which Android 13 and later otherwise hide
- refresh when returning to the app, and stop refreshing while it is in the background
- avoid a possible crash when a new day appears while the list is loading
- end today's unlock timeline at the current time
- keep a screen event and an unlock that happen in the same millisecond

### Changed

- sync every three hours with WorkManager
- merge the "database" and "system" versions into a single app, in English only
- publish releases from version tags, signed with one key

## [0.9.3] - 2026-10-15

### Fixed

- add German strings for the export and interval screens
- follow the system 12/24-hour clock setting

### Changed

- add 0.9.3 changelog
- enable R8 code and resource shrinking for release builds

## [0.9.2] - 2026-10-07

### Fixed

- show chart and color actions in the toolbar again

### Changed

- add 512px store icon and 0.9.2 changelog

## [0.9.1] - 2026-10-01

### Fixed

- prevent weekday average chart crash for colored apps

### Changed

- add screenshots taken on an emulator with generated data

## [0.9.0] - 2026-10-01

### Added

- remember the last export directory
- offer to share the database after exporting
- add browser tab capture history
- add remove old exports option for periodic export cleanup
- add unlock timeline chart showing lock/unlock periods per day
- add one-time export dialog with directory picker and GZIP compression
- add optional GZIP compression for periodic database export
- add fixed filename option for periodic database export
- add usage timeline chart with full history navigation

### Fixed

- target the installed package in every build variant
- reopen browser session after transient interruptions
- detect incognito mode in Vanadium browser
- resolve usage interval storage bugs (double-counting, zero-duration, midnight-crossing)
- add QUERY_ALL_PACKAGES permission for app icon visibility on Android 11+
- prevent NPE in EventLogWrapper when className is null on Android 16

### Changed

- regenerate Gradle wrapper from the official 8.4 release
- rewrite store metadata for the fork
- exclude dependency metadata block from APKs
- remove browser tab capture accessibility service
- change application ID to aah.mozart.usagedirectplus
- replace upstream contact details with fork's own
- simplify browser sessions to hostname-only tracking
- ignore compiled artifacts
- commit remaining workspace changes
- normalize app ids and vacuum after upgrade
- Add CLAUDE.md project instructions
- Add CI/CD with versioning, changelog, and APK publishing
- Add test infrastructure and comprehensive test suite
- Update README with modernization details
- Modernize app to 2025 Android standards
- Add usage intervals detail screen for database flavor
- Fix duplicate usage intervals when EventLogRunnable runs twice per day
- Rebrand usageDirect to UsageDirectPlus
- Add usage intervals, screen event tracking, and periodic DB export
- Update donation name
- Update translation contributor name

## [0.8.1] - 2025-01-01

### Added

- Usage intervals detail screen for database flavor
- Test infrastructure and comprehensive test suite
- Modernized app to 2025 Android standards (Room, Kotlin coroutines, ViewBinding)

### Fixed

- Fix duplicate usage intervals when EventLogRunnable runs twice per day