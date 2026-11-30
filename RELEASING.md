# Releasing MĒDU for Android

A release is made by pushing a version tag. GitHub Actions (`.github/workflows/release.yml`) then
builds the signed APK and publishes the GitHub release with its notes.

## Versions

- Two numbers in `app/build.gradle.kts`, both bumped for every release:
  - `versionName`: the version people see, `MAJOR.MINOR.PATCH`. PATCH for fixes, MINOR for new
    features, MAJOR for breaking changes.
  - `versionCode`: a whole number that goes up by 1 each release. Android refuses to install an
    update whose `versionCode` isn't higher than the installed one.
- The tag is `versionName` with a `v` in front: `v0.2.0`. The workflow refuses a tag that doesn't
  match.
- Desktop, Android and server are versioned separately, each in its own repository.

## Signing

Every APK is signed with the same key, the one in `~/.android/debug.keystore` on the build machine
(SHA-256 `669697cc…0a507e`). Android only installs an update signed with the same key as the
installed app, so this key must never change and must be backed up.

GitHub gets it as the `ANDROID_KEYSTORE_B64` repository secret. To set it again:

```sh
base64 -w0 ~/.android/debug.keystore | gh secret set ANDROID_KEYSTORE_B64 -R craftpip/medu-android
```

The workflow checks the built APK's signature and stops if it was signed with any other key.

## Steps

1. Bump `versionName` and `versionCode` in `app/build.gradle.kts`.
2. Write the release notes in `docs/releases/v<version>.md`. They become the release's description.
   The workflow refuses a tag without this file.
3. Commit and push, then tag and push the tag:
   ```sh
   git commit -am "Release 0.2.0"
   git push
   git tag v0.2.0
   git push origin v0.2.0
   ```
4. Watch the build: `gh run watch`. The release appears at
   https://github.com/craftpip/medu-android/releases with `medu-android-<version>.apk`.
5. Website: once the release is out, set `ANDROID_VERSION` in the medu repo's
   `scripts/site/build_site.py` to the new version, then rebuild and push the site from the medu repo:
   ```sh
   python3 scripts/site/build_site.py .
   git commit -am "Website: link medu-android 0.x.y" && git push
   ```
   The download page links straight to this version's files.

## Fixing a release

- **Notes:** edit `docs/releases/v<version>.md`, push, then re-run the workflow:
  `gh workflow run release.yml -f tag=v0.2.0`.
- **A broken build:** don't move a published tag. Fix it and release the next version.
