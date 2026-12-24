# Ventoy for Android

An experimental Android port of Ventoy, maintained in the `Android-release` branch, with active development in `for-android-development`. This is a development project, not a production-ready installer.

## Requirements

- Android 9 (API 28) or newer with USB host/OTG support.
- JDK 17.
- Android SDK Platform 36 and Build Tools 36.0.0.
- Gradle 8.13 (provided through the included wrapper).
- Android Gradle Plugin 8.13.2.

## Build

Clone the repository and enter the Android project:

```sh
git clone --branch for-android-development https://github.com/Sumon-Kayal/Ventoy.git
cd Ventoy/Android
```

Configure the Android SDK using `ANDROID_HOME` or an untracked `local.properties` file containing `sdk.dir=/path/to/android/sdk`. Install the required SDK packages and accept their licenses using Android Studio or the SDK command-line tools.

On Linux and macOS:

```sh
./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug
```

On Windows:

```bat
gradlew.bat --no-daemon assembleDebug testDebugUnitTest lintDebug
```

The expected debug APK location is `app/build/outputs/apk/debug/app-debug.apk`. Alternatively, open the Android directory in Android Studio.

## Project structure

| Path | Purpose |
| --- | --- |
| `app/src/main/java/com/sumon/ventoy/` | Android application and USB inspection code |
| `app/src/main/res/` | Resources, themes and launcher icons |
| `app/src/main/AndroidManifest.xml` | Application and USB host declarations |
| `gradle/wrapper/` | Gradle wrapper and distribution checksum |
| `../.github/workflows/android-build.yml` | Debug build, unit tests and lint |
| `../.github/workflows/android-codeql.yml` | Java security analysis |
| `../.github/workflows/android-regression.yml` | Foundation integrity checks |

## Current development status

The application includes preliminary USB mass-storage discovery, permission handling, read-only SCSI block access, MBR/GPT inspection, heuristic Ventoy detection, settings and installation dialog previews. The confirmation action is preview-only. USB transport recovery fails closed when host-side endpoint reset cannot be guaranteed; cancellation checks occur between verified EFI write batches and other installation stages. These features require build and physical-device verification.

Public installation and update operations remain disabled. Experimental internal code implements SCSI block writes with read-back verification, MBR/GPT metadata, Ventoy boot-region generation, exFAT formatting and EFI image installation. These routines can modify or erase disk contents when invoked by authorized engineering callers; they are not exposed as public installation actions. Native Ventoy integration, the update engine, physical USB validation and end-to-end boot compatibility validation remain incomplete. Disk-image tests and optional QEMU boot observations do not establish production readiness. The current project must not be treated as a working Ventoy installer.

## Continuous integration

Android workflows run on pushes to `Android-release`, `android-release` and `for-android-development`, and on pull requests targeting either release-branch spelling. They can also be started manually. All Android jobs use `ubuntu-latest`, Java 17 and SHA-pinned GitHub Actions. Superseded automatic runs are cancelled; manually requested asset builds have independent concurrency groups. The build workflow runs assembly, unit tests, lint and independent exFAT checks, and uploads successful debug APK artifacts for three days. The regression workflow validates the project foundation and runs unit tests. CodeQL analyzes Android Java/Kotlin sources with security-extended queries. Robolectric retrieves runtime dependencies from Maven Central (`https://repo.maven.apache.org/maven2`).

Manual builds can supply an upstream Ventoy version and trusted archive SHA-256 to prepare installation assets, generate MBR/GPT disk images and capture BIOS/UEFI QEMU screenshots. Screenshots require manual inspection and do not prove bootability. See [physical USB validation](USB_TESTING.md) for release gates. CI and physical verification remain required.

## Contributing

Keep Android changes isolated from the upstream desktop implementation. Do not commit generated build output, local SDK paths or signing credentials. Test changes with the Gradle wrapper and review CI results before claiming functionality.

## License

See the [repository license](../COPYING) and applicable upstream notices. This experimental port is not an official Android release from the upstream Ventoy project.
