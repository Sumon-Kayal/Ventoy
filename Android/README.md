# Ventoy for Android

An experimental Android port of [Ventoy](https://github.com/ventoy/Ventoy) for USB mass-storage devices connected through USB OTG.

[![Android build](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-build.yml/badge.svg?branch=for-android-development)](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-build.yml)
[![Regression tests](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-regression.yml/badge.svg?branch=for-android-development)](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-regression.yml)
[![CodeQL](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-codeql.yml/badge.svg?branch=for-android-development)](https://github.com/Sumon-Kayal/Ventoy/actions/workflows/android-codeql.yml)

> [!WARNING]
> This project is experimental. Public installation and update operations are disabled. Native disk-writing code is not qualified for production use. Never test on a drive containing important data.

## Overview

- USB OTG device discovery and permission management.
- USB BOT/SCSI transport and disk inspection.
- MBR/GPT partition inspection and preliminary Ventoy detection.
- Read-only native installation and update preflight.
- Experimental native installation and update engines.

The release branch is `Android-release`; active development takes place in `for-android-development`.

## Table of contents

- [Development status](#development-status)
- [Requirements](#requirements)
- [Build from source](#build-from-source)
- [Project structure](#project-structure)
- [Native architecture](#native-architecture)
- [Trusted native assets](#trusted-native-assets)
- [Read-only native operation workflow](#read-only-native-operation-workflow)
- [Regression and release qualification](#regression-and-release-qualification)
- [Continuous integration](#continuous-integration)
- [Contributing](#contributing)
- [License](#license)

## Development status

The application implements USB mass-storage discovery, permission handling, BOT transport, SCSI block access, REQUEST SENSE diagnostics, MBR/GPT inspection, heuristic Ventoy detection, an adaptive light/dark interface and read-only installation/update review workflows. Initial capacity discovery retries transient unit-attention or becoming-ready responses up to three times; it never retries a failed write or an established-session data command. BOT checks command and transfer geometry before sending the CBW. The optional JNI backend uses usbfs endpoint recovery to reset host and device endpoint state; unsuccessful recovery closes the transport. Cancellation after completed write chunks attempts a cache flush without replaying a write. The confirmation action remains preview-only.

USB support is scoped to SCSI-transparent Bulk-Only Transport (not USB Attached SCSI). GET MAX LUN discovers logical units, but production commands remain restricted to LUN 0 until explicit LUN selection is implemented. Logical sectors from 512 to 16384 bytes can be inspected; the Android UI reports the actual sector size and only permits Ventoy installation/update previews for 512-byte sectors. Physical USB qualification remains pending.

Read-only MBR/GPT inspection validates boot indicators, primary bounds, protective MBR geometry and overlaps. GPT inspection validates the primary header and entry CRCs, disk and partition identifiers, and entry geometry. Strict backup verification uses the same validated primary snapshot and compares the declared entry bytes. Native update qualification requires the supported canonical protective MBR and 128-entry GPT layout with matching valid backups; hybrid MBRs and extended MBR containers are not eligible for native updates. Partition table slots are retained even when entries are empty, so the heuristic does not mistake a later partition for the installed EFI partition.

Public installation and update operations remain disabled. Native installation and update engines are implemented and have passed disposable file-backed MBR/GPT install, update and reinstall tests with both synthetic fixtures and the authenticated Ventoy 1.1.19 Linux release. Physical USB behavior, firmware boot and actual ISO boot compatibility remain unqualified. This is an independent Android implementation of Ventoy disk operations, not a drop-in build of the desktop installer.

## Requirements

- Android 9 (API 28) or newer with USB host/OTG support.
- JDK 17.
- Android SDK Platform 36 and Build Tools 36.0.0.
- Gradle 8.13 (provided through the included wrapper).
- Android Gradle Plugin 8.13.2.
- Android NDK r28c (`28.2.13676358`) and CMake 3.22.1.

## Build from source

Clone the repository and enter the Android project:

```sh
git clone --branch for-android-development https://github.com/Sumon-Kayal/Ventoy.git
cd Ventoy/Android
```

Configure the Android SDK using `ANDROID_HOME` or an untracked `local.properties` file containing `sdk.dir=/path/to/android/sdk`. Install the required SDK packages and accept their licenses using Android Studio or the SDK command-line tools.

### Linux and macOS

```sh
./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug
```

### Windows

```bat
gradlew.bat --no-daemon assembleDebug testDebugUnitTest lintDebug
```

The expected debug APK location is `app/build/outputs/apk/debug/app-debug.apk`. Alternatively, open the Android directory in Android Studio.

## Project structure

| Path | Purpose |
| --- | --- |
| `app/src/main/java/com/sumon/ventoy/` | Android application and USB inspection code |
| `app/src/main/cpp/` | Native block I/O, disk inspection, partitioning, formatting, EFI, bootloader and installation/update engines |
| `scripts/prepare-ventoy-assets.py` | Package authenticated native assets from upstream release archives or reference images |
| `scripts/generate-ventoy-reference-images.sh` | Generate reference images in an isolated disposable Linux VM |
| `scripts/test-prepare-ventoy-assets.py` | Asset packaging regression tests |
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
| `tests/run-native-image-integration.sh` | File-backed native integration and independent image inspection |
| `../.github/workflows/android-native-integration.yml` | Automatic synthetic and pinned upstream release image tests, QEMU ISO execution matrix, manual independently pinned artifact integration |
| `tests/native_boot_image.py`, `tests/native_boot_fixture.c` | Provenance-bound disposable exFAT fixture insertion and byte verification |
| `tests/build_native_boot_fixture.sh`, `tests/native_verify_iso_boot.py` | GRUB ISO fixture and QMP/serial execution verification |

## Native architecture

| Layer | Responsibility |
| --- | --- |
| USB BOT/SCSI and JNI block I/O | Bounded sector reads/writes, flush, cancellation and transport recovery |
| Native disk and FAT inspection | MBR/GPT geometry, EFI file markers, installed version and Secure Boot configuration |
| Partition engine | MBR/GPT layout planning and metadata writing, including GPT backup metadata |
| exFAT engine | Data partition formatting and metadata verification |
| EFI engine | Image digest and FAT structure validation, bounded writes and read-back verification |
| Bootloader engine | Scheme-specific bootstrap and core placement, disk identity handling |
| Installation engine | Preflight, partitioning, formatting, EFI and bootloader writes, verification |
| Update engine | Existing installation preflight, EFI and bootloader updates, verification |
| Java bridge and controller | Plan binding, exclusive transport lease, cancellation, approval and typed failures |
| Android UI | Inspection, read-only preflight and localized confirmation |

The identity-aware bootloader path uses the Ventoy disk UUID at byte offset 384 of sector zero. Installation generates a fresh nonzero UUID; update preserves the existing UUID and partition metadata except for MBR byte 446 (active flag 0x80) or GPT VTOYEFI attribute bit 63 and the corresponding entry-array and header CRCs. Update preserves LBAs 2040–2047. The intended core region ends at LBA 2048, starting at LBA 1 for MBR or LBA 34 for GPT. Fresh installations place the data partition at LBA 2048; updates accept supported existing layouts with later data starts and retain their geometry. The EFI partition is 32 MiB. GPT reserves space for backup metadata. Update is intended to leave the data partition and reserved tail untouched. These are implementation contracts, not verified hardware guarantees.

## Trusted native assets

The native asset manager expects a manifest and six files under `app/src/main/assets/ventoy/`:

- `manifest.properties` (authenticated by an independently trusted SHA-256).
- `boot-mbr.img` and `boot-gpt.img`.
- `core-mbr.img` and `core-gpt.img`.
- `efi-secure.img.gz` and `efi-plain.img.gz`.

The preferred asset preparation path requires only Python 3.10+ and mtools; it does not run the upstream installer or access block devices. Obtain the Linux archive SHA-256 independently from [Ventoy's official download page](https://www.ventoy.net/en/download.html), then run from `Android/`:

```sh
python3 scripts/prepare-ventoy-assets.py \
  --archive /path/to/ventoy-1.1.19-linux.tar.gz \
  --version 1.1.19 \
  --archive-sha256 <independently-verified-archive-sha256> \
  --output /tmp/native-ventoy-assets
```

The archive path authenticates before parsing, extracts only the three expected regular members, applies the upstream MBR/GPT core placement and explicit GPT patches, and preserves the original Secure Boot EFI image. The plain image replaces the x64 and IA32 shim paths with the upstream real GRUB executables and removes the same enrollment files as the upstream Linux installer. It uses FAT renames rather than the original delete-and-rewrite operation, so plain-image bytes may differ from a desktop-generated reference; the fallback payloads and unchanged boot files are verified. Repeated preparation is required to produce identical output in the same toolchain.

Alternatively, use the reference-image generator only inside a disposable Linux VM with the required upstream release and loop-device tooling. Review the script before invoking its privileged disk operations. Independently authenticate the upstream release before generating references.

For both approaches, review the resulting manifest digest independently before trusting it for an APK. Archive authentication and successful disk-image tests do not establish firmware bootability.

Supply the trusted manifest digest using Gradle property `ventoyManifestSha256` or environment variable `VENTOY_MANIFEST_SHA256`. For example, with an independently verified digest in the environment:

```sh
./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug
```

The Gradle verifier checks the manifest digest, required files, asset digests and bounded decompressed EFI size/digest. Runtime preparation independently authenticates the manifest and selected assets. An empty trust anchor permits a debug build only when native assets are absent; release builds require trusted assets. Do not treat the presence of assets or a successful build as authorization to write disks.

## Read-only native operation workflow

1. Connect a compatible USB OTG device, select it and inspect its capacity and installation metadata. The main screen shows asset availability and explains disabled actions.
2. Choose **Review installation options**, then select MBR/GPT, Secure Boot and reserved space in MiB. The dialog estimates the data and EFI partition sizes using 512-byte sectors. Devices above the MBR addressing limit require GPT.
3. Without trusted native assets, review a geometry-only summary; no native operation is started. With trusted assets, the controller prepares a read-only native installation plan.
4. **Review update options** requires identified installation metadata and trusted assets. Select the desired Secure Boot configuration; the existing partition layout is not editable for an update.
5. Review the bound device, capacity, disk UUID, partition geometry, versions and safety warnings within the confirmation window. Progress shows actual stages rather than simulated percentages.
6. Complete the review or cancel. Both paths explicitly reject production writes, and the result remains visible until dismissed. A refresh, device change or stopped activity invalidates open configuration dialogs.

The controller retains an exclusive lease and the same transport across preflight and a bounded confirmation window. Approval is single-use. Cancellation, expiration, disconnection, permission loss, asset authentication, preflight, execution and cleanup failures are classified separately. Partial failures carry a disk-modification warning. Activity lifecycle and operation-generation checks suppress stale UI callbacks. The production execution gate remains disabled independently of the UI.

## Regression and release qualification

Development tests cover native block I/O, disk inspection, FAT access, partition planning/writing, exFAT metadata, EFI verification, bootloader identity, installation and update paths, asset packaging, Java bridge, controller simulation and UI resources/lifecycle. Native C tests use synthetic disk fixtures; Robolectric tests simulate Android state. Asset authentication tests use an in-memory stream source with the production verifier. The file-backed integration suite uses the real engine on newly created regular files; it checks MBR/GPT install, update, reinstall, protected-region preservation and negative authorization cases. Synthetic fixtures are not bootable and do not qualify upstream release assets.

Before enabling public writes, require successful compilation, native and JVM regression runs, lint and security analysis, authenticated asset generation, independent disk-image verification, BIOS/UEFI boot checks, actual ISO boot testing, and physical USB qualification including interruption and recovery scenarios. See [USB testing](USB_TESTING.md). No automatic rollback or recovery of overwritten data is promised.

## Continuous integration

### Automated workflows

Android workflows run on pushes to `Android-release`, `android-release` and `for-android-development`, and on pull requests targeting either release-branch spelling. They can also be started manually. All Android jobs use `ubuntu-latest`, Java 17 and SHA-pinned GitHub Actions. Superseded automatic runs are cancelled; manually requested asset builds have independent concurrency groups. The build workflow runs assembly, unit tests, Python boot-verifier unit tests, lint and independent exFAT checks, and uploads successful debug APK artifacts for three days. The build and regression workflows provision the pinned NDK and CMake. The build verifies native recovery library packaging for arm64-v8a, armeabi-v7a, x86 and x86_64. The regression workflow validates the project foundation and runs unit tests. Separate CodeQL jobs analyze Android Java/Kotlin and the ARM64 native C build with security-extended queries. Robolectric retrieves runtime dependencies from Maven Central (`https://repo.maven.apache.org/maven2`).

### File-backed native image integration

Run the host-only synthetic suite on Linux with GCC/Clang and Python 3.11 or later:

```sh
cd Android
bash tests/run-native-image-integration.sh --output /tmp/ventoy-native-integration
```

Choose an output path that does not already exist. This creates disposable regular files only, compiles with ASan/UBSan, and independently checks both partition schemes, exFAT boot geometry, EFI contents, UUID preservation and protected sectors. No loop or physical block devices are accessed. For an upstream asset test, supply `--assets /path/to/ventoy --manifest-sha256 <independently-trusted-digest>`. The automatic CI upstream job downloads Ventoy 1.1.19 using the official SHA-256 pinned in the workflow, executes the asset producer regressions, checks reproducible preparation, exercises the real native engine with those assets, and publishes `native-ventoy-assets`, `native-release-images` and diagnostic artifacts for three days. The derived digest is reported as test provenance, not an automatically trusted APK release anchor. The manual CI job retrieves a named same-repository asset artifact and requires an independently reviewed digest. Neither a synthetic nor a real-asset image run is evidence of firmware bootability.

### Native-generated firmware boot regression

After the automatic pinned upstream integration job succeeds, four matrix jobs consume its same-run image artifact and verify the source commit, manifest SHA-256, individual image SHA-256 and partition geometry. Each case tests both installed and updated images. The host helper copies the data partition to a private regular file, uses upstream libexfat to insert the fixture, remounts it read-only and verifies the payload, then runs independent read-only exFAT checking. Only after confirming that partition geometry, boot/core sectors and EFI bytes are unchanged does the harness publish a disposable QEMU image.

The small dual-firmware GRUB rescue ISO contains a unique serial execution marker. QEMU runs with TCG, no networking and disposable snapshots; QMP screenshots and OCR identify Ventoy's menu and select the ISO. A pass requires the payload's execution marker on the guest serial output, not just a filename in the Ventoy menu. Diagnostics include the ISO digest, source image provenance, QEMU and serial logs, OCR and screenshots. Non-enforcing OVMF is used for UEFI. This verifies a specific bootable GRUB ISO if the matrix passes; it is not proof of Linux/Windows operating-system ISO compatibility, enrolled Secure Boot, or physical USB operation. The matrix is implemented; successful QEMU results must be verified on CI.

### Manual asset builds and boot verification

Manual builds can supply an upstream Ventoy version and trusted archive SHA-256 to prepare installation assets, generate MBR/GPT disk images and run automated QEMU menu checks for BIOS and UEFI. Each job populates a disposable image with `ventoy-test.iso`, a non-bootable menu-listing fixture, and uses QMP screenshots and Tesseract OCR to require Ventoy-specific menu text and the fixture filename within 120 seconds. Screenshots, OCR output and QEMU logs are retained for diagnosis. This checks menu discovery, not ISO execution or physical USB boot. Actual successful matrix results have not yet been established. See [physical USB validation](USB_TESTING.md) for release gates. All six push and pull-request workflow runs passed for commit `262b92c05f8a08178de02bfb47ac1b3107fbc060`. This is a historical verification result, not a guarantee for later commits or physical USB devices.

## Contributing

Keep Android changes isolated from the upstream desktop implementation. Do not commit generated build output, local SDK paths or signing credentials. Test changes with the Gradle wrapper and review CI results before claiming functionality.

## License

See the [repository license](../COPYING) and applicable upstream notices. This experimental port is not an official Android release from the upstream Ventoy project.
