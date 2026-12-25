# Ventoy for Android

An experimental Android port of Ventoy, maintained in the `Android-release` branch, with active development in `for-android-development`. This is a development project, not a production-ready installer.

## Requirements

- Android 9 (API 28) or newer with USB host/OTG support.
- JDK 17.
- Android SDK Platform 36 and Build Tools 36.0.0.
- Gradle 8.13 (provided through the included wrapper).
- Android Gradle Plugin 8.13.2.
- Android NDK r28c (`28.2.13676358`) and CMake 3.22.1.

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
| `app/src/main/cpp/` | JNI USB endpoint recovery and CMake configuration |
| `app/src/test/` | Host JVM and Android regression tests |
| `app/src/main/res/` | Resources, themes and launcher icons |
| `app/src/main/AndroidManifest.xml` | Application and USB host declarations |
| `tools/verify_qemu_boot.py` | QMP and OCR boot-menu verifier |
| `tools/prepare_boot_fixture.sh` | Populate disposable disk images with an ISO listing fixture |
| `tools/test_verify_qemu_boot.py` | Menu recognition and QMP failure unit tests |
| `gradle/wrapper/` | Gradle wrapper and distribution checksum |
| `../.github/workflows/android-build.yml` | Debug build, unit tests and lint |
| `../.github/workflows/android-codeql.yml` | Java/Kotlin and native C/C++ security analysis |
| `../.github/workflows/android-regression.yml` | Foundation integrity checks and unit tests |

## Current development status

The application implements USB mass-storage discovery, permission handling, BOT transport, SCSI block access, REQUEST SENSE diagnostics, MBR/GPT inspection, heuristic Ventoy detection, settings and installation dialog previews. GET MAX LUN discovers logical units, but production commands remain restricted to LUN 0. The optional JNI backend uses usbfs endpoint recovery to reset host and device endpoint state; unsuccessful recovery closes the transport. Failed writes are not automatically replayed. The confirmation action is preview-only. Cancellation checks occur between verified EFI write batches and other installation stages. Physical USB qualification remains pending.

Public installation and update operations remain disabled. Experimental internal code implements SCSI block writes with read-back verification, MBR/GPT metadata, Ventoy boot-region generation, exFAT formatting and EFI image installation. These routines can modify or erase disk contents when invoked by authorized engineering callers; they are not exposed as public installation actions. Native USB recovery is integrated; this is not a complete port of the upstream native Ventoy engine. The update engine, physical USB validation and end-to-end boot compatibility validation remain incomplete. Disk-image tests and optional automated QEMU menu checks do not establish production readiness. The current project must not be treated as a working Ventoy installer.

## Continuous integration

Android workflows run on pushes to `Android-release`, `android-release` and `for-android-development`, and on pull requests targeting either release-branch spelling. They can also be started manually. All Android jobs use `ubuntu-latest`, Java 17 and SHA-pinned GitHub Actions. Superseded automatic runs are cancelled; manually requested asset builds have independent concurrency groups. The build workflow runs assembly, unit tests, Python boot-verifier unit tests, lint and independent exFAT checks, and uploads successful debug APK artifacts for three days. The build and regression workflows provision the pinned NDK and CMake. The build verifies native recovery library packaging for arm64-v8a, armeabi-v7a, x86 and x86_64. The regression workflow validates the project foundation and runs unit tests. Separate CodeQL jobs analyze Android Java/Kotlin and the ARM64 native C build with security-extended queries. Robolectric retrieves runtime dependencies from Maven Central (`https://repo.maven.apache.org/maven2`).

Manual builds can supply an upstream Ventoy version and trusted archive SHA-256 to prepare installation assets, generate MBR/GPT disk images and run automated QEMU menu checks for BIOS and UEFI. Each job populates a disposable image with `ventoy-test.iso`, a non-bootable menu-listing fixture, and uses QMP screenshots and Tesseract OCR to require Ventoy-specific menu text and the fixture filename within 120 seconds. Screenshots, OCR output and QEMU logs are retained for diagnosis. This checks menu discovery, not ISO execution or physical USB boot. Actual successful matrix results have not yet been established. See [physical USB validation](USB_TESTING.md) for release gates. All six push and pull-request workflow runs passed for commit `262b92c05f8a08178de02bfb47ac1b3107fbc060`. This is a historical verification result, not a guarantee for later commits or physical USB devices.

## Contributing

Keep Android changes isolated from the upstream desktop implementation. Do not commit generated build output, local SDK paths or signing credentials. Test changes with the Gradle wrapper and review CI results before claiming functionality.

## License

See the [repository license](../COPYING) and applicable upstream notices. This experimental port is not an official Android release from the upstream Ventoy project.
