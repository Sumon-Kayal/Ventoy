# Physical USB OTG validation

Status: pending. Android CI uses `ubuntu-latest`; passing CI is a prerequisite, not a substitute for this procedure. The public destructive installation and update entry points must remain disabled until the prerequisites below are satisfied.

## Prerequisites

- Passing Android build, lint, unit tests and independent read-only exFAT checks.
- Genuine upstream release authenticated independently; native manifest SHA-256 pinned and all selected boot, core and EFI assets verified. Verify the canonical exFAT upcase table.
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
| Inspect a drive with non-512-byte logical sectors | Correct sector size and capacity reported; installation/update previews disabled |
| Unit attention or becoming-ready during capacity discovery | Bounded retry of initial discovery only; permanent failures reported without writing |
| Malformed protective MBR, overlapping entries or invalid GPT backup | Corrupt primary metadata is rejected; a valid primary remains inspectable; no native update plan for malformed or hybrid layouts |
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

## Native installation and update matrix

Run every applicable combination on expendable media using a reviewed engineering build. Record results separately; none are claimed as passed by this document.

| Partition style | Operation | Secure Boot configuration |
| --- | --- | --- |
| MBR | Fresh install | Enabled and disabled |
| GPT | Fresh install | Enabled and disabled |
| MBR | Update | Enabled to enabled, disabled to disabled, enabled to disabled, disabled to enabled |
| GPT | Update | Enabled to enabled, disabled to disabled, enabled to disabled, disabled to enabled |

Repeat with zero and nonzero reserved space, multiple drive capacities, supported Android versions and representative OTG adapters. Test unsupported sector sizes and insufficient capacity as rejection cases. Use an independently authenticated older supported Ventoy installation for update tests; record source and target versions. Firmware Secure Boot state is distinct from the EFI image configuration.

## Identity and preservation checks

| Check | Expected result |
| --- | --- |
| Fresh installation | Nonzero new 16-byte Ventoy UUID at sector-zero offsets 384–399 |
| Repeated fresh installation | New UUID, not copied from the reference image |
| Update | Existing UUID and sector-zero bytes 440–511 unchanged except MBR byte 446 may be repaired to 0x80 |
| MBR core | LBA 1 through 2047 matches the authenticated core |
| GPT core | LBA 34 through 2047 matches the authenticated core, including GPT-specific patches |
| GPT metadata | Valid primary and backup headers, entry arrays and CRCs |
| Data partition | Starts at LBA 2048; valid exFAT after installation |
| EFI partition | Exactly 65536 logical 512-byte sectors; matches selected trusted EFI image |
| Reserved tail | Matches approved geometry; unchanged by update |
| Update data preservation | Entire data partition hash and representative file hashes unchanged |

Capture full before/after disk images where practical, using a separate trusted computer and unmounted media. Compare update images sector by sector: changes must be limited to the authorized EFI partition, scheme-specific core region below LBA 2040 and bootstrap bytes, plus only MBR byte 446 repaired to 0x80 or GPT VTOYEFI attribute bit 63 and corresponding entry-array and header CRCs in both GPT copies. Preserve LBAs 2040–2047 and the existing UUID. Validate the approved geometry against independent partition inspection. Include sentinel files and nonzero reserved-tail patterns. Reject unexpected differences; do not repair before preserving evidence.

## Trust and failure qualification

| Scenario | Expected outcome |
| --- | --- |
| Missing trust anchor or assets | Preview unavailable; no writes |
| Modified manifest, boot, core or compressed/raw EFI digest | Authentication failure; no writes |
| Confirmation rejection or expiration | Single-use approval invalidated; no writes |
| Stale approval or changed device/capacity | Rejected; no writes |
| Permission revoked before execution | Permission-loss failure; no writes |
| Disconnect before execution | Disconnection failure; no writes |
| Cancel before execution | Cancellation; no writes |
| Stop or destroy Activity during confirmation | Dialog dismissed, approval invalidated, lease released |
| Failure during partition, format, EFI, bootloader or verification stage | No success report; warn if disk may have changed |
| Cleanup failure | Failure reported, destructive flag retained where applicable |
| Primary failure plus cleanup failure | Primary failure preserved with cleanup warning |
| Public build with valid assets | Preflight only; production write gate remains disabled |

Use simulated faults for deterministic timing and cleanup exceptions, then repeat physically applicable cases on expendable hardware. Record stage, typed failure reason, destructive flag and independent disk comparison. Check that reconnecting requires fresh inspection and that failed writes are not automatically replayed.

## Partial failure and recovery

Stop testing the affected drive, allow the operation to terminate and release its lease, and do not reuse the old approval. Preserve logs and capture the disk state independently before attempting recovery. Do not assume rollback, filesystem integrity or bootability. For an expendable drive, restore a known-good image or reinitialize using a trusted desktop installer only after confirming the target identity. If unexpected valuable data is present, stop destructive work and seek recovery assistance. Never use repair or reinstallation as proof that the failed operation was safe.

## Independent verification

On a separate Linux computer identify the test drive by model and capacity using lsblk. Do not run repair commands. Inspect the partition table, run fsck.exfat -n on the unmounted data partition, and verify the EFI partition contents against the trusted image. Test legacy BIOS and UEFI separately for both MBR and GPT. For UEFI, test firmware Secure Boot off and on where supported, recording any required enrollment and expected rejection of incompatible configurations. Confirm the Ventoy menu, then boot a known-good supported ISO to its live environment or installer entry screen without installing to the host. Repeat after updates and verify existing ISO files remain unchanged. Record ISO version and digest, firmware mode and actual boot result. Record failures and preserve logs without personal identifiers. QEMU screenshots are observation artifacts only; confirm the actual Ventoy menu and ISO boot separately.

## Release gate

Keep both public write gates disabled until all of the following are evidenced for the exact candidate commit and authenticated asset manifest:

- Successful Android compilation, native and JVM regression tests, lint and security analysis.
- Independent MBR/GPT, exFAT, EFI, bootloader and UUID verification.
- Successful applicable BIOS/UEFI and actual ISO boot tests before and after updates.
- Physical USB qualification, including cancellation, disconnection, permission loss and partial failure handling.
- Verified update preservation of data, partition metadata (except the exact repairs above), UUID and reserved space.
- Review of exclusive access, single-use approvals, lifecycle handling and cleanup.
- Resolution of outstanding safety defects and explicit maintainer approval of any production-gate change.

Record each result as pass, fail, not tested or not applicable with justification, plus commit, asset digest, device details and evidence location. Missing evidence is not a pass. A passing CI build alone is not evidence of hardware compatibility.
