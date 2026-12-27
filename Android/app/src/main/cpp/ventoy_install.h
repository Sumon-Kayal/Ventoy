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

/* Identity-aware installation contract. Keep legacy structures unchanged
 * until native and JNI callers migrate. All nested options and asset bytes
 * must remain immutable for the entire preflight/execution/verification
 * sequence. identity.policy must be UUID_INSTALL and disk_uuid must be
 * nonzero, freshly generated for this installation by a trusted random
 * source. The boot UUID is independent of the GPT GUIDs.
 */
typedef struct {
    ventoy_android_install_options options;
    ventoy_android_boot_identity identity;
} ventoy_android_install_identity_options;

/* Bind the approved geometry and exact boot UUID together. Recompute and
 * compare both before any destructive I/O. This does not authenticate the
 * physical device or replace the caller's exclusive device lease.
 */
typedef struct {
    ventoy_android_install_plan layout;
    uint8_t disk_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
} ventoy_android_install_identity_plan;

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

/* Migration API: implementations and JNI bindings are added separately.
 * Preflight is read-only, validates the nonzero installation identity and
 * scheme-specific boot assets using the identity-aware bootloader validator,
 * and clears the entire output plan on failure.
 */
int ventoy_android_preflight_install_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    ventoy_android_install_identity_plan *plan);

/* Same authorization, progress, cancellation and partial failure semantics
 * as ventoy_android_install. Reject a changed UUID or stale geometry before
 * mutation. Use the identity-aware bootloader writer, preserving disk
 * signature and partition metadata during bootstrap publication.
 */
int ventoy_android_install_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    const ventoy_android_install_identity_plan *plan,
    bool explicitly_authorized,
    ventoy_android_install_progress progress,
    void *progress_context,
    ventoy_android_install_result *result);

/* Read-only verification compares the effective bootstrap (template bytes
 * 0..439 with the plan UUID substituted at bytes 384..399), not the raw
 * reference template. Verify the complete supplied core extent and existing
 * partition/filesystem/EFI checks. The bootloader writer preserves bytes
 * 440..511 as observed immediately before bootloader publication; this
 * verifier does not independently attest their historical values.
 */
int ventoy_android_verify_installation_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    const ventoy_android_install_identity_plan *plan);

#ifdef __cplusplus
}
#endif
#endif
