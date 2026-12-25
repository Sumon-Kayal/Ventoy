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

/* Read-only detection and preflight. Require a recognized canonical
 * Ventoy layout, known installed version and Secure Boot configuration,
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
 * partition tables, disk signature and reserved tail; writes are limited
 * to the existing EFI extent, validated core extent and MBR bootstrap
 * bytes (sector zero read-modify-write). No filesystem formatting.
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

#ifdef __cplusplus
}
#endif
#endif
