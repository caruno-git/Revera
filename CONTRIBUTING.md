# Contributing to Myspoti

Thanks for helping. Bug reports (with a diagnostic report from Settings), fixes and translations are all welcome.

## Build and test

Requirements: JDK 17+ and the Android SDK (compileSdk 37). The Android project is in `base/`.

```bash
cd base
./gradlew assembleDebug
./gradlew :app:testDebugUnitTest :api-streaming service:test :api-ytmusic:test :api-web:test
```

Put your SDK path in `base/local.properties` (`sdk.dir=...`). The live API tests (`:host-cdp:test`) need a desktop Chrome signed in to the Web Player; see the README.

The YTM page bridge has synthetic Node-based tests in `:api-ytmusic:test`; install Node.js to run them rather than skip them. YTM parser and pagination tests use fixtures without an account. When changing shared WebView or playback code, check both account paths. Provider-specific rows and continuation tokens must not include unrelated recommendation shelves.

## Changes

- Keep a change focused, and write it like the code around it. Texts in the repository (code, comments, strings in `values/`, docs) are in English; translations go in the matching `values-xx/` folder.
- Add or update a unit test when you fix a bug or change a rule.
- Commit messages are one plain sentence in English that says what changes for the user (or what was wrong), not a list of files.

## Rules

- **Extensions API:** an extension call that is accepted today must never become an error. New fields and calls are fine; removing, renaming or tightening an existing one is not.
- **streaming service:** Myspoti talks to streaming service the way its Web Player does. No contribution may bypass, weaken or work around streaming service's protections (protected media, licences, attestation, rate limits), and none may add a streaming service audio download or decryption.
- **License:** Myspoti is GPL-3.0. Your contribution is released under the same license. If you reuse this code in another project, keep the notices, credit Myspoti (https://github.com/kota-zo/myspoti) and publish your complete source under GPL-3.0; closing the source or changing the license is a violation.
