# Physical USB OTG validation

Status: pending. Android CI uses `ubuntu-latest`; passing CI is a prerequisite, not a substitute for this procedure. The public destructive installation entry point must remain disabled until the prerequisites below are satisfied.

## Prerequisites

- Passing Android build, lint, unit tests and independent read-only exFAT checks.
- Genuine upstream assets verified against trusted release SHA-256; canonical upcase table packaged and verified.
- MBR/GPT BIOS/UEFI boot screenshots reviewed and actual Ventoy menu confirmed.
- Review installation UI wiring, device identity and capacity checks, cancellation, lifecycle handling and exclusive access. Do not proceed if Android or another application has mounted the target.
- Use a dedicated expendable USB drive with no valuable data. Disconnect all other removable drives. Use a charged Android device and reliable OTG adapter.
- Use an explicitly reviewed engineering build only; never bypass the public safety gate in a distributed APK.

## Read-only USB communication qualification

Run this stage before any destructive engineering tests; installation assets and
boot verification are not required for read-only inspection. Use the debug APK
from a passing build and record its commit, phone model, Android version, OTG
adapter and drive model. Keep the public Install and Update gates disabled.

| Case | Expected result |
| --- | --- |
| Attach and grant permission | Device inspection reports capacity and partition style |
| Deny permission, then reconnect | No disk writes; permission can be requested again |
| Inspect known MBR and GPT drives | Geometry agrees with independent computer inspection |
| Inspect a multi-LUN reader | Only LUN 0 is addressed in production |
| Disconnect during inspection | No success report for an incomplete operation; reconnect permits fresh inspection |
| Repeated attach/inspect/detach | No stale device state or leaked connection |
| Native library unavailable or endpoint reset rejected | Failed recovery closes the transport |
| Endpoint stall on a controlled USB test fixture | Successful reset clears host and device endpoint state; failed reset closes transport |

Use a controlled fixture for stall injection; do not deliberately damage a drive.
A normal successful inspection does not exercise the native recovery ioctl.
Record the actual result of each case as pass, fail or not tested. Compare
read-only test disk contents independently before and after testing where practical.

## Destructive test matrix

Record Android version, device model, adapter, USB drive model, capacity, logical sector size, APK commit and asset release version.

| Case | Expected result |
| --- | --- |
| USB permission denied | No writes |
| Confirmation declined | No writes |
| Missing or corrupt asset | No writes |
| Device detached before confirmation | No writes |
| Capacity changed after inspection | No writes |
| Unsupported logical sector size | No writes |
| MBR installation | Verified writes, valid exFAT and EFI partitions |
| GPT installation | Verified writes, valid primary and backup GPT |
| Reserved space | Partition boundaries match requested reservation |
| Cancellation before writes | No writes |
| Cancellation or disconnect during writes | Explicit partial-modification warning; no success report |
| USB endpoint stall with failed native recovery | Transport closes safely; no automatic write replay |
| Cancellation during EFI image write | Stop between verified batches; no rollback or success report |
| Activity recreation | No duplicate installation; operation state accurately represented |

For negative cases compare before/after disk hashes on a separate trusted computer. For interruption tests use only an expendable drive and expect it may need reformatting.

## Independent verification

On a separate Linux computer identify the test drive by model and capacity using lsblk. Do not run repair commands. Inspect the partition table, run fsck.exfat -n on the unmounted data partition, and verify the EFI partition contents against the trusted image. Test BIOS and UEFI boot where available, then copy a known-good supported ISO and confirm it boots. Record failures and preserve logs without personal identifiers. QEMU screenshots are observation artifacts only; confirm the actual Ventoy menu and ISO boot separately.

## Release gate

Do not enable installation for general users until all prerequisite checks and relevant physical cases pass, unresolved safety defects are fixed, and the tested commit is recorded. A passing CI build alone is not evidence of hardware compatibility.
