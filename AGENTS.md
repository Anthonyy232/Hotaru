# Working on Hotaru

A Jellyfin app for Meta Quest 3 and 3S. `./gradlew check :app:quest:assembleDebug` needs JDK 21 and must pass.

- Run `prek run --all-files` to check tracked files and run Ruff. Use `./gradlew spotlessApply` for Kotlin and Gradle scripts. The `check` task verifies formatting.
- Run `prek run actionlint --all-files` to check workflow syntax and expressions. Run `ruby .github/check-workflows.rb` to check job timeouts and action pins.
- In a clone without custom Git hooks, `git config --local core.hooksPath .githooks` enables commit message checks.
- Pushing, amending and force-pushing are allowed. Ask before publishing a release or submitting to a store.
- The README is for users: update it only for a feature big enough that they would care.
- UI and playback changes can only be verified on a headset.

## Release notes

Open with the release banner. If users need to act before updating, put a bold **Before updating** notice immediately below it with the steps and what happens if they skip them.

Use only the sections `### New`, `### Improved` and `### Fixed` that have changes. Write one line per change from the user's perspective. Finish with install links and a **Full changelog** comparison with the previous release.
