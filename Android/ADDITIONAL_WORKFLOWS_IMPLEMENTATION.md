# Ventoy for Android — Additional workflow implementation

**Date:** 25 December 2026  
**Repository:** Sumon-Kayal/Ventoy  
**Target branch:** `for-android-development`  
**Pull request:** [#2](https://github.com/Sumon-Kayal/Ventoy/pull/2)  
**Status:** Phase 1 file-backed integration passed locally and in GitHub Actions with authenticated Ventoy 1.1.19. Phase 2 native ISO execution matrix is implemented; QEMU, Secure Boot and remaining qualification phases require verification.

## 1. Scope and existing CI

Retain `android-build.yml`, `android-regression.yml`, and `android-codeql.yml`. The existing workflows cover APK compilation, lint, native and Java unit regressions, conditional legacy boot-menu verification, and security analysis. Avoid duplicating those checks without adding independent coverage.

Keep the native compilation and Python asset tests passing before adding further required checks. Do not disable `-Werror` or sanitizers to obtain a green build.

## 2. Shared implementation requirements

- Place new YAML files under `.github/workflows/` and supporting harnesses under `Android/tests/` (proposed paths, to be reconciled with the actual repository).
- Use read-only repository permissions by default, pinned action revisions, explicit timeouts, and reproducible toolchain versions.
- Support `workflow_dispatch` with source branch/ref selection where appropriate. Validate input values and pass them through environment variables rather than interpolating untrusted input into shell scripts.
- Run bounded checks on push and pull request; run expensive matrices on a schedule or manually. Hardware tests are manual only.
- Retain diagnostic artifacts for three days (72 hours), including failure logs. Never upload secrets or personal disk contents.
- Fail on missing required harnesses, zero executed tests, crashes, failed assertions, or invalid assets. Explicitly identify optional skipped checks.
- Use disposable sparse disk images for hosted CI. Never access host physical block devices.
- Keep public production disk writes disabled until qualification is complete.

## 3. Implementation sequence

### Phase 1 — `android-native-integration.yml`

**Purpose:** Exercise the actual native install/update engine through a file-backed block I/O adapter.

- [x] Implement a host test executable linked to the same native engine sources used by Android.
- [x] Implement bounded file-backed sector reads, writes, flushes and cancellation; reject out-of-range operations.
- [x] Authenticate native asset manifests against an independently supplied trusted SHA-256 digest (manual trusted-artifact run).
- [x] Prepare all six native assets unprivileged from the upstream archive, check its independently published digest and repeatability, test the real engine and publish same-repository artifacts.
- [x] Generate sparse MBR and GPT images with reserved-tail sentinels and secure/plain EFI variants.
- [x] Run fresh install, update, reinstall, and negative preflight tests; inspect the resulting images independently.
- [x] Build with strict compiler warnings and ASan/UBSan; upload image metadata and logs, plus authenticated test images.

**Acceptance:** Real native engine calls succeed for valid fixtures; invalid fixtures fail safely; images pass independent layout checks. Synthetic automatic runs exercise the engine without bootable firmware. The pinned upstream archive job additionally exercises the actual release boot assets, and a separate manual job consumes an independently pinned manifest. Local native file-backed tests passed with Ventoy 1.1.19; CI run results must be checked independently. Hardware and boot qualification remain pending.

### Phase 2 — native boot matrix in `android-native-integration.yml`

**Dependency:** Phase 1 native-generated images and trusted assets.

- [x] Consume same-run verified native images, binding image identity to the source commit, manifest digest and individual image digests.
- [x] Add a small dual-firmware GRUB ISO fixture with a unique execution marker; retain the recipe and fixture digest.
- [x] Configure MBR/BIOS, MBR/UEFI, GPT/BIOS and GPT/UEFI QEMU matrix for installed and updated images; execution results pending.
- [x] Implement QMP selection and require the GRUB ISO payload serial execution marker, not merely the Ventoy menu.
- [x] Configure repeat after update.
- [ ] Add enforcing Secure Boot cases with documented key enrollment and firmware configuration.
- [x] Capture serial output, screenshots and QEMU logs; fail on timeout or missing success marker.

**Acceptance:** All supported matrix entries reach the fixture's boot success marker. Report unsupported firmware combinations explicitly. Menu-only checks do not qualify as ISO boot tests.

### Phase 3 — `android-disk-integrity.yml`

**Dependency:** Phase 1 file-backed adapter and image generation.

- [ ] Independently validate MBR entries, GPT primary/backup headers and entry CRCs, FAT/exFAT structures and partition bounds.
- [ ] Populate the data partition with test files; compare file SHA-256 digests before and after update.
- [ ] Verify preservation of Ventoy UUID, reserved LBAs 2040–2047, additional partitions and reserved-tail data during updates.
- [ ] Permit only documented metadata repairs (MBR active flag, GPT attributes and corresponding CRCs).
- [ ] Cover noncanonical existing partition offsets and authorized GPT-to-MBR reinstall; check stale GPT metadata removal.
- [ ] Inject read/write/flush failures, cancellation and simulated detach at deterministic boundaries; verify no writes outside permitted ranges and accurate failure reporting.
- [ ] Exercise sparse 8, 16, 32, 64 and 128 GB images in bounded or scheduled matrices.

**Acceptance:** Protected regions and user files remain unchanged during successful updates. Interrupted operations are reported accurately; do not assume rollback or bootability after interruption unless independently verified.

### Phase 4 — `android-instrumentation.yml`

- [ ] Configure AndroidX instrumentation runner and add actual tests under `Android/app/src/androidTest/`.
- [ ] Test launch, JNI loading, native initialization, permission state, confirmation, cancellation, rotation and lifecycle behavior.
- [ ] Introduce injectable USB/device abstractions for deterministic simulated attach/detach and permission denial tests.
- [ ] Use x86_64 emulators with KVM on supported runners; run API 28, 30, 33, 35 and 36 where system images are available.
- [ ] Execute `./gradlew connectedDebugAndroidTest` from `Android/`; collect test XML and logcat, and reject zero-test runs.

**Acceptance:** Instrumentation assertions execute and pass. Emulator USB simulation is not evidence of physical OTG support.

### Phase 5 — `android-fuzz.yml`

- [ ] Implement LLVM libFuzzer harnesses for native MBR/GPT inspection, partition planning, FAT/exFAT parsing and Ventoy detection.
- [ ] Add valid and malformed seed corpora and bounded in-memory/file-backed I/O; prevent physical disk access.
- [ ] Add separate JVM-compatible fuzz harnesses for Java manifest, USB BOT and SCSI response parsing where applicable; do not pretend Java parsers are C targets.
- [ ] Build native targets with Clang, libFuzzer, ASan and UBSan; use per-input timeouts and memory limits.
- [ ] Run approximately 60 seconds per target for bounded PR checks and 15 minutes per target for scheduled/manual checks.
- [ ] Upload minimized crash inputs and sanitizer reports; convert confirmed defects into deterministic regression tests.

**Acceptance:** Every configured target runs a nonzero number of inputs, with no unhandled crashes, sanitizer violations or hangs within the allotted budget.

### Phase 6 — `android-compatibility.yml`

- [ ] Verify native library packaging and ELF dependencies for arm64-v8a, armeabi-v7a, x86 and x86_64.
- [ ] Verify JNI exports, minimum API 28, target SDK configuration and API availability.
- [ ] Check 16 KB ELF segment alignment and APK ZIP alignment using the Android SDK tools; test on a 16 KB runtime where available.
- [ ] Validate 32-bit/64-bit integer handling and native sector arithmetic.
- [ ] Test Android API 28–36 (including 31 and 32) on available compatible emulator images; use physical ARM devices for ARM runtime qualification where needed.
- [ ] Reuse APK build artifacts rather than rebuilding identical packages unnecessarily. Use JDK 17, NDK r28c and CMake 3.22.1 unless the repository changes its pinned toolchain.

**Acceptance:** All four packaged ABIs pass static checks; runtime coverage is recorded separately and never inferred from compilation alone.

### Phase 7 — `android-usb-hardware.yml`

**Dependency:** Successful earlier phases, dedicated hardware and an explicitly authorized test build.

- [ ] Provision a dedicated self-hosted Linux runner, physical Android phone, wireless ADB and disposable USB OTG test media.
- [ ] Restrict execution to manual dispatch from trusted refs with protected environment approval; never run untrusted PR code on the hardware runner.
- [ ] Require explicit destructive-operation confirmation, exclusive hardware lock and positive allowlisted device identification. Abort on ambiguous identity or unexpected capacity.
- [ ] Test permission handling, raw I/O, MBR/GPT install, update, ISO preservation, cancellation, disconnect and repeated cycles.
- [ ] Verify BIOS/UEFI and Secure Boot on suitable hardware; record device model, Android version, USB bridge and firmware details.
- [ ] Collect sanitized logs and independent integrity results. Keep personal and system drives excluded.

**Acceptance:** Documented physical qualification passes on representative hardware. Do not enable public disk writes automatically from this workflow.

## 4. Final workflow inventory

| File | Status | Execution policy |
| --- | --- | --- |
| android-build.yml | Existing | Push, PR, manual |
| android-regression.yml | Existing | Push, PR, manual |
| android-codeql.yml | Existing | Push, PR, manual |
| android-native-integration.yml | Authenticated native image tests passed; native ISO execution matrix implemented, results pending | Bounded push/PR, manual |
| android-boot-test.yml | Matrix integrated into native integration workflow; enforcing Secure Boot pending | Scheduled/manual refinement planned |
| android-disk-integrity.yml | Planned | Bounded push/PR, scheduled/manual |
| android-instrumentation.yml | Planned | Bounded push/PR, scheduled/manual |
| android-fuzz.yml | Planned | Bounded push/PR, scheduled/manual |
| android-compatibility.yml | Planned | Bounded push/PR, scheduled/manual |
| android-usb-hardware.yml | Planned | Protected manual only |

## 5. Delivery and release gates

Implement one phase at a time on the existing development branch. Review each diff, run the relevant CI checks, and resolve failures before marking a phase complete. Trigger bot review after substantive changes. Update README and USB_TESTING documentation to reflect verified results rather than planned capabilities.

Before the first public alpha with disk writing enabled, require passing native and Java regressions, APK build/lint, CodeQL, authenticated native asset integration, actual ISO boot tests, disk integrity checks, and physical USB qualification. Review recovery limitations explicitly.

## 6. Manual push through Termux

After the actual implementation files are available, extract them at the repository root, inspect the diff, and commit only intended files:

```sh
pkg install git tar
termux-setup-storage
git clone -b for-android-development https://github.com/Sumon-Kayal/Ventoy.git
cd Ventoy
# Replace the archive name with the actual implementation archive.
tar -tf /sdcard/Download/ventoy-tests.tar
tar -xf /sdcard/Download/ventoy-tests.tar
git status --short
git diff --check
git add .github/workflows Android
git diff --cached --stat
git commit -m "Add Android testing workflows and harnesses"
git push origin for-android-development
```

This Markdown document is a roadmap only. It does not contain executable workflow YAML or test harnesses, and no new workflow has been pushed or verified as part of its creation.
