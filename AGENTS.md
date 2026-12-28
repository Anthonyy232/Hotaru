# Working on Hotaru

A Jellyfin app for Meta Quest 3 and 3S. `./gradlew check :app:quest:assembleDebug` needs JDK 21 and must pass.

- CI runs `ruby .github/check-workflows.rb` to check job timeouts and action pins.
- In a clone without custom Git hooks, `git config --local core.hooksPath .githooks` enables commit message checks.
- Pushing, amending and force-pushing are allowed. Ask before publishing a release or submitting to a store.
- The README is for users: update it only for a feature big enough that they would care.
- UI and playback changes can only be verified on a headset.
