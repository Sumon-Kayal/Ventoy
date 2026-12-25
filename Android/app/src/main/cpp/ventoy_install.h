/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_INSTALL_H
#define VENTOY_ANDROID_INSTALL_H

#include "ventoy_bootloader.h"
#include "ventoy_efi.h"
#include "ventoy_format.h"

#ifdef __cplusplus
extern "C" {
#endif

/* All assets are borrowed, immutable and must remain valid throughout
 * preflight, installation and verification. The caller is responsible for
 * obtaining authentic, scheme-specific upstream boot assets and a trusted
 * digest of the prepared EFI image. Secure Boot mode is specified once,
 * in efi.secure_boot. Reserved space is expressed in 512-byte sectors. */
typedef struct {
    ventoy_android_partition_options partition;
    ventoy_android_format_options format;
    ventoy_android_boot_assets boot;
    ventoy_android_efi_assets efi;
    uint8_t disk_guid[16];
    uint8_t data_guid[16];
    uint8_t efi_guid[16];
} ventoy_android_install_options;

typedef struct {
    ventoy_android_partition_plan partitions;
    ventoy_android_exfat_layout exfat;
} ventoy_android_install_plan;

typedef enum {
    VENTOY_ANDROID_INSTALL_PREFLIGHT = 0,
    VENTOY_ANDROID_INSTALL_PARTITIONS,
    VENTOY_ANDROID_INSTALL_FORMAT,
    VENTOY_ANDROID_INSTALL_EFI,
    VENTOY_ANDROID_INSTALL_BOOTLOADER,
    VENTOY_ANDROID_INSTALL_VERIFY,
    VENTOY_ANDROID_INSTALL_COMPLETE
} ventoy_android_install_stage;

/* Synchronous stage notification, not a percentage or a durability claim.
 * Invoked on the calling thread at stage boundaries. Callback must not
 * reenter the engine, mutate options or access the device. Cancellation
 * is requested through the block I/O cancelled callback. */
typedef void (*ventoy_android_install_progress)(
    void *context, ventoy_android_install_stage stage);

/* Failure stage is the stage in progress when the first error occurred.
 * status is zero on success or negative errno on failure.
 * destructive_started is conservative: true once partition mutation is
 * attempted, even if no write ultimately succeeds. */
typedef struct {
    ventoy_android_install_stage stage;
    int status;
    bool destructive_started;
} ventoy_android_install_result;

/* Read-only preflight: validate geometry, GPT GUIDs where applicable,
 * filesystem options, boot assets and EFI integrity/configuration.
 * Check existing partition state for unsupported conversions and reject
 * missing required I/O callbacks. Clear output on failure. A successful
 * plan does not authorize writes or guarantee subsequent installation. */
int ventoy_android_preflight_install(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    ventoy_android_install_plan *plan);

/* Destructive fresh installation, not an update. Caller must confirm
 * device identity, capacity and data-loss consent and hold exclusive
 * access throughout. Reject absent authorization before device I/O.
 * Recompute preflight and reject stale or inconsistent supplied plans.
 * Create partitions, format data, install EFI and bootloader, then verify.
 * Stop on first failure or cancellation; no retries or rollback.
 * Do not report COMPLETE until all verification succeeds. On failure
 * after mutation begins, media may be partially installed or unusable.
 * Progress and result may be NULL. Return negative errno on failure. */
int ventoy_android_install(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    const ventoy_android_install_plan *plan,
    bool explicitly_authorized,
    ventoy_android_install_progress progress,
    void *progress_context,
    ventoy_android_install_result *result);

/* Read-only verification of a freshly installed empty Ventoy disk:
 * canonical partition layout, exFAT metadata, complete EFI image and
 * expected bootloader/core bytes. Revalidate options and plan without
 * requiring write or flush callbacks. Propagate cancellation and errors.
 * This is not a general filesystem checker, firmware boot test, or
 * cryptographic Secure Boot signature verification. */
int ventoy_android_verify_installation(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    const ventoy_android_install_plan *plan);

#ifdef __cplusplus
}
#endif
#endif
