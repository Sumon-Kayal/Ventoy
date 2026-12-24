# Ventoy for Android

An experimental Android port of Ventoy, maintained in the `android-release` branch. This is a development project, not a production-ready installer.

## Requirements

- Android 9 (API 28) or newer with USB host/OTG support.
- JDK 17.
- Android SDK Platform 36 and Build Tools 36.0.0.
- Gradle 8.13 (provided through the included wrapper).
- Android Gradle Plugin 8.13.2.

## Build

Clone the repository and enter the Android project:

```sh
git clone --branch android-release https://github.com/Sumon-Kayal/Ventoy.git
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

The application includes preliminary USB mass-storage discovery, permission handling, read-only SCSI block access, MBR/GPT inspection, heuristic Ventoy detection, settings and installation dialog previews. These features require build and physical-device verification.

Installation and update operations are disabled. Native Ventoy integration, disk writing, bootloader installation and end-to-end compatibility testing are not implemented. The current project must not be treated as a working Ventoy installer. No successful APK build is asserted by this document.

## Continuous integration

Android workflows run on pushes and pull requests targeting `android-release`, and can also be started manually. Successful build runs upload debug APK artifacts for three days. Foundation regression checks do not substitute for physical USB testing.

## Contributing

Keep Android changes isolated from the upstream desktop implementation. Do not commit generated build output, local SDK paths or signing credentials. Test changes with the Gradle wrapper and review CI results before claiming functionality.

## License

See the [repository license](../LICENSE) and applicable upstream notices. This experimental port is not an official Android release from the upstream Ventoy project.
