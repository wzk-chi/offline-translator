# Project Instructions

## Build

- Do not build this project locally. Never run `gradlew` / Gradle compile, assemble, install or any other build task on the local machine.
- Builds run only through GitHub Actions, and only when the user explicitly asks for a build.
- After code edits, verify by reading the code and other non-build checks. To validate compilation or produce an APK, ask the user first before triggering anything.

## Download

- Use `aria2` (`aria2c`) for all project downloads, including GitHub Actions APK artifacts.
- Enable resume with `aria2c --continue=true` when retrying an interrupted download. If `aria2c` is unavailable, report that before using another downloader.
