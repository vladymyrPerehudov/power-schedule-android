# Power Schedule (Android)

A small app that fetches the Ternopil outage schedule from the API behind
https://poweron.toe.com.ua when you tap **Fetch now** and shows it as:

    New: 2026-12-09 (published 09:21)
    Power on: 00:00-11:30
    No power: (11:30) 12:00-15:00 (15:30)
    ...

Numbers in parentheses are the grey (switching) zone: the start before an outage
and the end after it.

## Build

1. Put the `android/` folder in the root of the repository.
2. Create `.github/workflows/build-apk.yml` (content in this archive).
3. GitHub -> Actions -> "Build Android APK" -> Run workflow.
4. When the run is green, open it and download the `power-schedule-apk` artifact
   (a zip with `app-debug.apk`). Unzip, copy to the phone, install it
   (allow installing from unknown sources when asked).

## Notes

- The APK is signed with the committed debug keystore (`android/app/debug.keystore`),
  so new builds install over the old one. It is only meant for personal use.
- Settings (group, `x-debug-key`, `time`) are editable in the app, so a change on
  the site does not need a rebuild.
