# Development and build

Toolchain, building the APK, tests, and CI. Installing a released APK is in [the README's "Installation"](../README.md#installation).

## Toolchain and dependencies

Versions are recorded only in these files, which are authoritative:

| Item | Source |
|---|---|
| Android Gradle Plugin, Kotlin (used only for the Compose compiler plugin), Compose BOM, Media3, smbj, and other libraries | `gradle/libs.versions.toml` |
| Gradle | `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties`; the version CI uses is in `.github/workflows/build.yml` |
| compileSdk, targetSdk, minSdk, Java/JVM target, `versionCode`/`versionName` | `app/build.gradle.kts` |
| Permissions, required hardware (gyroscope, OpenGL ES 3.0), Activity settings | `app/src/main/AndroidManifest.xml` |

Key build settings:

- AGP has built-in Kotlin support, so `app/build.gradle.kts` does not apply the `kotlin-android` plugin.
- Media3's `DataSource` and `MediaCodecSelector` are `@UnstableApi`; lint allows them with `disable += "UnsafeOptInUsageError"`.
- BouncyCastle, a dependency of smbj, brings duplicate `META-INF` files. They are excluded in `packaging.resources.excludes`.
- No Google Play services, analytics, ads, or crash reporting dependencies. Keep it that way when adding dependencies.

## Building the APK

Releases on GitHub are the normal way to install. To build your own APK:

### On GitHub (no Android Studio needed)

`.github/workflows/build.yml` builds on every push. In a fork or your own copy of the repository:

1. Open the **Actions** tab; "Build APK" runs after each push.
2. When it finishes, download `VR180Player` under **Artifacts** at the bottom of the run page (a zip that contains the APK).
   Without the fixed signing key below, it is named `VR180Player-random-key`.
3. Copy the APK to the phone and install it (allow "Install unknown apps").

### Fixed signing key

Without it, each cloud build generates a new debug key, so a new build cannot be installed over an old one.
Generate a key once and store it in GitHub Secrets:

```bash
keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey \
  -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
base64 -w0 debug.keystore   # copy the output
```

In the repository, go to **Settings → Secrets and variables → Actions**, add `DEBUG_KEYSTORE_BASE64`, and paste the output.
The release build is signed with the same key (see [CI](#ci-githubworkflowsbuildyml)).

### With Android Studio

1. Open this folder with the latest Android Studio (it must support the AGP version the project uses; see `gradle/libs.versions.toml`).
2. The project does not include a `gradlew` executable. Android Studio handles it from `gradle/wrapper/gradle-wrapper.properties`.
3. Connect the phone and run.

## Command-line build

The project does not include `gradlew`. Before the first command-line build, generate the wrapper locally with an installed Gradle, using
the version in `gradle-wrapper.properties`:

```bash
gradle wrapper --gradle-version <version from gradle-wrapper.properties>
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. When a local build passes no version, `versionName` is `0.0.0-dev` and `versionCode` is 1.

## Unit tests

`app/src/test/` holds JVM unit tests (JUnit 4). Apart from the screenshot tests in `screenshot/` (below), they cover logic without UI (some run on Robolectric for Android classes):

- Player calculations (seek distance, repeat steps, time format, angle conversion, lens vertical position): `player/PlayerMath.kt`.
- Resolution tags in file names and variant priority: `source/VariantNames.kt`.
- Controller button layouts and automatic selection: `input/ControllerProfile.kt`.
- Round-trip JSON conversion of profiles and defaults for missing fields: `model/Profiles.kt`.
- Browse options, type records, saved positions and bookmarks (newest first, cap, manual type wins): `data/ProfileStore.kt`.
- Video list scan, variant grouping, sorting and filters: `ui/BrowserListing.kt`.
- Reading and saving scene calibration when the file next to the video is out of reach: `data/SceneRepository.kt`.
- SMB error classification and the single retry: `smb/SmbErrors.kt`.
- Stick and key repeat: `input/ControllerInput.kt`.
- Gyro check line fit, visible lens area, "Set forward" angles: `tracking/DriftMeter.kt`, `render/LensArea.kt`, `vrui/CalibrationPages.kt`.
- Video type rules (projection, file name words, frame shape): `source/VideoTypeRules.kt`.
- Recentering and drift compensation: `tracking/Recenter.kt`.
- Start folder and parents of a bookmarked NAS folder: `source/FileSource.kt`.

The `org.json` in android.jar is only a stub, so the tests depend on `org.json:json` separately. To run them from the command line: `./gradlew testDebugUnitTest`.

## Screenshot tests

`app/src/test/java/com/example/vr180/screenshot/ScreenshotTest.kt` renders phone screens (home, video list, NAS connection, settings, screen calibration)
with demo data in English and Traditional Chinese, on the JVM with Robolectric native graphics and Roborazzi, on a Pixel 5 sized screen.

`VrMenuScreenshotTest.kt` in the same folder saves the VR menu pages (`*_vr_*.png`) the same way: `VrMenu` draws each page on a bitmap, so layout and cut-off text can be
checked without a headset. How large and sharp the panel looks in space, and gaze control, still need a device.

- CI runs them with `-Proborazzi.test.record=true` and uploads the PNGs as the artifact `screenshots`. Download it to check layouts before testing on a device.
- `docs/screenshots/` holds the images the READMEs show. After a UI change, copy the matching files from the latest `screenshots` artifact there.
- They only record; they do not fail when a screen looks different.
- Running them locally needs JDK 21 (Robolectric runs the `targetSdk` API level only on Java 21 or later). The first run downloads Robolectric's android-all jar (several hundred MB) into `~/.m2`.
- VR playback (OpenGL, sensors, hardware decoding) and real NAS connections cannot be rendered here and must be verified on a device.

## Version numbers

CI computes them from git and passes them to `app/build.gradle.kts` as the Gradle properties `appVersionName` and `appVersionCode`:

- Take the latest `vX.Y.Z` tag and the number of commits after it, `n` (`git describe --tags --long`).
- `versionName`: `X.Y.Z` when `n = 0`, otherwise `X.Y.Z-dev.n`.
- `versionCode`: `(X × 10000 + Y × 100 + Z) × 100 + n`, with `n` capped at 99. A later version is always larger, so it can be installed over an earlier one.
- Without a tag: `0.0.0-dev` and 1.

## CI (.github/workflows/build.yml)

- Triggers: every branch push, pull requests, and manual runs from the Actions page (`workflow_dispatch`). Tag pushes do not build (see [Releases](#releases-githubworkflowsreleaseyml)).
  Pushes and pull requests that change only `docs/` or `*.md` do not build.
- Dedupe: if an earlier build of the same commit has succeeded, the whole build is skipped. If an earlier build is still running, the check waits for it (up to 35 minutes):
  success skips, failure builds again, so a pull request never shows a pass for a commit whose build failed.
  Only earlier builds count, so two builds pushed at the same time do not wait for each other. Manual runs always build.
  For pull requests the PR head commit is compared (the event's own SHA is GitHub's merge commit), so a branch push and its pull request build only once.
- Steps: install JDK 21, the Android SDK, and the pinned Gradle version (with cache); validate the two shaders in `render/Shaders.kt`
  with `glslangValidator` (they compile only at app runtime, so Gradle cannot catch syntax errors); compute the version number;
  run `gradle testDebugUnitTest assembleRelease`; upload `app/build/outputs/apk/release/*.apk` as the artifact `VR180Player`
  (`VR180Player-random-key` when the fixed signing key is not available, so a release never picks it up).
  The release build is signed with the same fixed key as the debug build (`signingConfig` in `app/build.gradle.kts`), so it installs over versions released as debug builds.
- Fixed signing key: when the secret `DEBUG_KEYSTORE_BASE64` is set, it is decoded to `~/.android/debug.keystore`, so every build has the same signature.
  For how to generate the key, see [Fixed signing key](#fixed-signing-key).

## Releases (.github/workflows/release.yml)

A release reuses the APK that CI already built for the commit; nothing is compiled again.

1. Push the changes to `main` and wait for **Build APK** to pass.
2. On the Actions page, choose **Release** › **Run workflow** on `main`. Every field is optional:
   - **bump** (default `patch`) and **version**: a blank version is computed from the latest `vX.Y.Z` tag by bumping the chosen part
     (`v0.1.16` → patch `0.1.17`, minor `0.2.0`, major `1.0.0`; `0.0.1` etc. when there is no tag). A filled-in version is used as is.
   - **notes**: blank notes are built from the commit subjects since the previous tag: `feat:` under "New", `fix:` under "Fixes"
     (the type prefix is removed), subjects without a Conventional Commits prefix under "Other"; other prefixed types (`ci:`, `docs:`, `chore:`, `build:` …) are left out.
     A compare link is added. With none of these, the notes say "Maintenance release.".
   - **prerelease** (default no; use it for test builds not yet checked on a device).
3. The workflow:
   - stops if the version is not `X.Y.Z`, `vX.Y.Z` already exists, or the secret `DEBUG_KEYSTORE_BASE64` is missing (an APK with a different signature cannot be installed over the old version);
   - finds the `VR180Player` artifact uploaded by a successful Build APK run of the same commit, and stops if there is none
     (the build failed or is still running, the commit changed only docs, the build had no fixed signing key, or the artifact expired after 90 days).
     In that case run Build APK manually on `main` (manual runs always build) and release again;
   - renames it to `VR180Player-X.Y.Z.apk` and creates the tag `vX.Y.Z` and the Release on that commit.

Tags created by the workflow do not trigger Build APK, so each commit builds only once.
Because the APK was built before the tag existed, its internal `versionName` is the development name of that commit (for example `0.1.16-dev.4`, shown only in the system's app info).
`versionCode` still grows with every commit, so the APK installs over the previous release, and later builds count from the new tag.

After creating the Release, the workflow keeps only the 3 newest Releases and deletes older ones with their APKs; their git tags are kept,
because version numbers are computed from tags and old code stays reachable by tag.

If a release needs different notes, edit the Release on GitHub afterwards. To redo a release, delete the Release and its tag first.

## Dependency updates (.github/dependabot.yml)

Dependabot checks Gradle dependencies (`gradle/libs.versions.toml`) and GitHub Actions weekly and opens pull requests; Build APK verifies them.
Minor and patch updates are grouped into one pull request, major updates get their own. Read the changelog before merging.
The Gradle version used by CI is pinned in `build.yml` (`setup-gradle`) and is not updated by Dependabot.

Dependabot runs cannot read repository secrets, so their APK is built with a random key and is not releasable.
Merge Dependabot pull requests with **Squash and merge**: the squashed commit is new on `main`, so `main` builds it once with the fixed key and that APK can be released.
If an update needs a code change (for example a higher `compileSdk`), push the change as an extra commit on the Dependabot branch before merging.

## Contributing

- Commit subjects follow Conventional Commits (`feat:`, `fix:`, `ci:`, `docs:`, `chore:`, `build:`) in English imperative mood; the body explains why.
  Release notes are built from these prefixes (see [Releases](#releases-githubworkflowsreleaseyml)); subjects without a prefix still appear, under "Other".
- Changes go through a pull request so they are reviewed and built before reaching `main`.
- Update the user documentation in the same change: `README.md` and `README.zh-TW.md` together, and the spec documents listed in [docs/README.md](README.md).
