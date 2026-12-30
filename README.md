# UsageDirectPlus

UsageDirectPlus is an Android app that keeps a permanent record of your screen time. Android itself forgets detailed usage after about ten days. This app saves every app session, screen event and unlock on your phone, and turns them into charts.

It has no internet permission, so your data stays on the phone unless you export or share it.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="24%" alt="Today's screen time, listed by app">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="24%" alt="Every session of one app on one day">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="24%" alt="Bar chart of screen time per day">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="24%" alt="Timeline of when the phone was unlocked">
</p>

## Features

- **Full history:** daily totals and the start and end of every session, with nothing deleted over time.
- **Charts:** time per day, long-term trend, weekday average, and daily usage and unlock timelines.
- **Backups:** export to a folder of your choice, by hand or on a schedule. Each file is checked after it is written.
- **Restore:** add a backup to a new phone or a fresh install without losing what is already recorded.
- **Status card:** shows the last sync, the last backup and any permission that is missing.
- **Home screen widget:** today's total at a glance.

## About this fork

This version aims to keep recording reliably on phones that limit background apps, such as Oppo phones with ColorOS. Compared with [aahmozart/UsageDirectPlus](https://github.com/aahmozart/UsageDirectPlus), it:

- syncs every three hours with WorkManager, and schedules itself again after a restart or an update
- records sessions in full when an app is open during a sync or at midnight
- checks each backup, warns you when one fails, and can restore it
- is a single app in English, without the separate "system" version and the translations

The [changelog](CHANGELOG.md) has the details.

## Install

There is no ready-made download for this fork, so build it from source. You need JDK 17 and the Android SDK (platform 34).

```bash
git clone https://github.com/colossalcap/UsageDirectPlus.git
cd UsageDirectPlus
./gradlew :Application:installDebug
```

This builds the app and installs it on a phone connected with USB debugging turned on. It runs on Android 8.0 and later.

> **Before you uninstall:** export your database first. Uninstalling deletes the history on the phone.

### Set up an Oppo phone

ColorOS can stop apps that work in the background. After installing:

1. Open the app and allow usage access when asked.
2. Go to **⋮ > Auto-export & Health** and tap **Allow unrestricted battery**.
3. Tap **App Info**, then allow auto launch and background activity. The names and places of these settings differ between ColorOS versions.
4. Choose a backup folder and turn on periodic export.

If the phone still delays a sync, the next one catches up. Android keeps about ten days of events, so nothing is lost unless the app is stopped for longer than that.

## Development

| Task | Command |
|---|---|
| Unit tests | `./gradlew :Application:testDebugUnitTest` |
| Tests on a phone or emulator | `./gradlew :Application:connectedDebugAndroidTest` |
| Lint | `./gradlew :Application:lintDebug` |
| Debug and release builds | `./gradlew :Application:assembleDebug :Application:assembleRelease` |

The app is written in Kotlin with Room, WorkManager and coroutines. See [CONTRIBUTING.md](CONTRIBUTING.md) for the project's rules and [docs/database.md](docs/database.md) for the layout of the exported database.

## Credits and licence

- [usageDirect](https://codeberg.org/fynngodau/usageDirect) by Fynn Godau is the original app.
- [UsageDirectPlus](https://github.com/aahmozart/UsageDirectPlus) by aahmozart added sessions, screen events and database export, and moved the app to Kotlin.
- Both build on Google's [AppUsageStatistics](https://github.com/googlesamples/android-AppUsageStatistics) sample (Apache 2.0).
- The icon is by m4TZ (CC BY-SA).

Licensed under the [GNU General Public License v3.0](LICENSE) or later.
