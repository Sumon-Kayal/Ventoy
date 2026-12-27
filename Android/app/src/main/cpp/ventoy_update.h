/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_UPDATE_H
#define VENTOY_ANDROID_UPDATE_H

#include "ventoy_info.h"
#include "ventoy_bootloader.h"
#include "ventoy_efi.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Prepared immutable assets must remain valid throughout the operation.
 * Caller supplies authentic scheme-specific boot assets and an independent
 * trusted digest of the EFI image. Target version must match the prepared
 * image's embedded version. Secure Boot configuration is efi.secure_boot.
 * Changing partition scheme, size, type or reserved space is unsupported. */
typedef struct {
    char target_version[VENTOY_ANDROID_VERSION_CAPACITY];
    ventoy_android_boot_assets boot;
    ventoy_android_efi_assets efi;
} ventoy_android_update_options;

typedef struct {
    ventoy_android_installation_info installed;
    ventoy_android_partition_plan partitions;
    char target_version[VENTOY_ANDROID_VERSION_CAPACITY];
    ventoy_android_efi_secure_boot target_secure_boot;
    uint8_t target_efi_sha256[VENTOY_ANDROID_EFI_SHA256_BYTES];
} ventoy_android_update_plan;

/* Identity-aware update configuration. Only UUID_PRESERVE is supported;
 * no replacement UUID may be supplied (disk_uuid must be all zero).
 * All nested options and borrowed assets remain immutable from preflight
 * through execution and verification. Legacy callers retain their API.
 */
typedef struct {
    ventoy_android_update_options options;
    ventoy_android_boot_identity identity;
} ventoy_android_update_identity_options;

/* Snapshot the existing raw Ventoy UUID at MBR bytes 384..399.
 * This binds the approved update to the observed UUID and legacy plan,
 * but is not proof of physical device identity. A zero existing UUID is
 * rejected conservatively by the identity-aware preflight.
 */
typedef struct {
    ventoy_android_update_plan update;
    uint8_t disk_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
} ventoy_android_update_identity_plan;

typedef enum {
    VENTOY_ANDROID_UPDATE_PREFLIGHT = 0,
    VENTOY_ANDROID_UPDATE_EFI,
    VENTOY_ANDROID_UPDATE_BOOTLOADER,
    VENTOY_ANDROID_UPDATE_VERIFY,
    VENTOY_ANDROID_UPDATE_COMPLETE
} ventoy_android_update_stage;

/* Synchronous stage notification on caller thread; no reentry, device
 * access or option mutation. Request cancellation via io->cancelled. */
typedef void (*ventoy_android_update_progress)(
    void *context, ventoy_android_update_stage stage);

typedef struct {
    ventoy_android_update_stage stage;
    int status;
    /* Conservative: true once the first mutation is attempted. */
    bool destructive_started;
} ventoy_android_update_result;

/* Read-only detection and preflight. Require a recognized existing
 * Ventoy layout (including supported later data starts), known installed
 * version and Secure Boot configuration,
 * valid target assets and matching embedded target version. Reject
 * unsupported geometry or missing required callbacks. Preserve existing
 * partition geometry and type; never create or format partitions.
 * Clear plan on failure. Detection is not proof of firmware bootability.
 * Success does not authorize mutation or guarantee update compatibility. */
int ventoy_android_preflight_update(
    const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    ventoy_android_update_plan *plan);

/* Caller must confirm device identity, capacity, update consent and
 * exclusive access. Reject absent authorization before device I/O.
 * Recompute preflight and reject stale plans. Preserve the data partition,
 * partition geometry, type, disk signature and reserved tail. Writes are
 * limited to the existing EFI extent, validated core extent below LBA 2040,
 * and MBR bootstrap bytes. The only partition metadata repairs permitted
 * are MBR byte 446 set to 0x80 or GPT VTOYEFI attribute bit 63 set with
 * matching entry-array and header CRCs in both GPT copies. No formatting.
 * Stop on first failure/cancellation; no retry or rollback. Failure may
 * leave Ventoy unbootable even if user data is untouched. Progress and
 * result may be NULL. Return zero or negative errno. */
int ventoy_android_update(
    const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    const ventoy_android_update_plan *plan,
    bool explicitly_authorized,
    ventoy_android_update_progress progress,
    void *progress_context,
    ventoy_android_update_result *result);

/* Read-only final verification: compare preserved partition geometry and
 * type, target version and Secure Boot markers, complete EFI image and
 * bootloader/core bytes. Do not require write/flush callbacks or expect
 * an empty data filesystem. Does not independently verify all user data
 * or cryptographic firmware signatures. Propagate cancellation/errors. */
int ventoy_android_verify_update(
    const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    const ventoy_android_update_plan *plan);

/* Identity-aware update API.
 * Read-only preflight validates the preserve policy, captures the existing
 * UUID, checks the target assets with the corrected bootloader validator,
 * and clears the entire output plan on failure. Core assets start exactly at
 * LBA 1 (MBR) or 34 (GPT), with exclusive upper bound LBA 2048.
 * The effective update write extent ends at LBA 2040 exclusive.
 * GPT patch bytes must match the upstream compatibility contract.
 */
int ventoy_android_preflight_update_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    ventoy_android_update_identity_plan *plan);

/* Require explicit authorization before device I/O and an exclusive lease
 * throughout. Recompute preflight and compare UUID and all legacy plan
 * fields before mutation. Recheck the approved UUID before bootloader
 * publication; never inject a reference-image UUID or a new UUID.
 * Guard writes to the existing EFI extent, effective core extent below
 * LBA 2040 and MBR bootstrap; preserve UUID bytes 384..399 and bytes
 * 440..511 except the documented MBR active flag repair. GPT metadata
 * repairs are restricted as described above. No partition geometry
 * changes, data filesystem writes or formatting. Preserve reserved tail.
 * Stop on first error/cancellation, without rollback.
 * Existing progress and partial-failure reporting semantics apply.
 */
int ventoy_android_update_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    const ventoy_android_update_identity_plan *plan,
    bool explicitly_authorized,
    ventoy_android_update_progress progress,
    void *progress_context,
    ventoy_android_update_result *result);

/* Read-only verification uses the effective bootstrap: target template
 * bytes 0..439 with the approved existing UUID substituted at 384..399.
 * Verify the effective core extent below LBA 2040, EFI image, target version,
 * Secure Boot marker and unchanged partition geometry/type. No write
 * or flush callbacks required. Historical metadata and user-data byte
 * equality are not independently attested by this verifier.
 */
int ventoy_android_verify_update_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    const ventoy_android_update_identity_plan *plan);

#ifdef __cplusplus
}
#endif
#endif
