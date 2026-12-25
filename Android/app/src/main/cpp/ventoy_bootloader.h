/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_BOOTLOADER_H
#define VENTOY_ANDROID_BOOTLOADER_H

#include <stddef.h>
#include <stdbool.h>
#include "ventoy_partition.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Upstream VentoyWorker.sh boot-region layout (512-byte logical sectors).
 * GPT patch offsets are absolute disk byte offsets, not core-relative.
 * Full installation assets may extend to LBA 2048 exclusive.
 * Updates preserve the eight reserved sectors immediately before data.
 */
#define VENTOY_ANDROID_BOOT_SECTOR_BYTES 512u
#define VENTOY_ANDROID_BOOT_UUID_OFFSET 384u
#define VENTOY_ANDROID_BOOT_UUID_BYTES 16u
#define VENTOY_ANDROID_BOOT_SIGNATURE_OFFSET 440u
#define VENTOY_ANDROID_BOOT_SIGNATURE_BYTES 4u
#define VENTOY_ANDROID_BOOT_BOOTSTRAP_BYTES 440u
#define VENTOY_ANDROID_BOOT_MBR_CORE_START 1u
#define VENTOY_ANDROID_BOOT_GPT_CORE_START 34u
#define VENTOY_ANDROID_BOOT_CORE_END_EXCLUSIVE 2048u
#define VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE 2040u
#define VENTOY_ANDROID_BOOT_MBR_CORE_SECTORS 2047u
#define VENTOY_ANDROID_BOOT_GPT_CORE_SECTORS 2014u
#define VENTOY_ANDROID_BOOT_GPT_MBR_PATCH_OFFSET 92u
#define VENTOY_ANDROID_BOOT_GPT_MBR_PATCH_VALUE 0x22u
#define VENTOY_ANDROID_BOOT_GPT_CORE_PATCH_DISK_OFFSET 17908u
#define VENTOY_ANDROID_BOOT_GPT_CORE_PATCH_VALUE 0x23u

typedef enum {
    VENTOY_ANDROID_BOOT_UUID_PRESERVE = 0,
    VENTOY_ANDROID_BOOT_UUID_INSTALL = 1
} ventoy_android_boot_uuid_policy;

/* Installation supplies a fresh nonzero disk-specific UUID (raw 16 bytes);
 * update preserves the existing UUID exactly. This is independent of GPT
 * disk/partition GUIDs. Preserve bytes 440..511 in both modes.
 * The caller must obtain fresh UUID bytes from a trusted random source.
 */
typedef struct {
    ventoy_android_boot_uuid_policy policy;
    uint8_t disk_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
} ventoy_android_boot_identity;

typedef struct {
    /* Borrowed, immutable, trusted Ventoy release assets.
     * The MBR template is exactly one 512-byte sector.
     * core_image contains the scheme-specific, prepared boot-region image.
     * Reference-image UUID bytes are not a reusable installation identity.
     * The legacy API retains the conservative update extent limit.
     */
    const uint8_t *mbr_template;
    size_t mbr_template_size;
    const uint8_t *core_image;
    size_t core_image_size;
    uint64_t core_start_sector;
} ventoy_android_boot_assets;

/* Validate geometry, partition plan and boot asset structure without I/O.
 * Require a valid MBR signature and nonempty sector-aligned core image.
 * Reject any core extent overlapping LBA 0, GPT metadata, the data
 * partition, or reserved installation metadata (including LBA 2040).
 * MBR core region starts no earlier than LBA 1; GPT no earlier than LBA 34.
 * Structural validation does not authenticate asset provenance or establish
 * bootability. Caller must verify release integrity and scheme compatibility.
 * Return zero or negative errno.
 */
int ventoy_android_validate_boot_assets(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets);

/* Internal destructive operation. Require explicit current authorization,
 * exclusive access to the confirmed device, and validated trusted assets.
 * Before any write, validate all arguments, callbacks and existing on-disk
 * partition layout against the plan. Reject a mismatched layout.
 * Install the prepared core image only within the validated boot region.
 * Replace MBR bootstrap bytes 0..439 from the supplied template, preserving
 * disk signature, reserved bytes, partition entries and signature (440..511).
 * Preserve all sectors outside the explicitly validated boot extent and LBA 0.
 * Write the core before publishing MBR bootstrap code. Flush and read back
 * each written batch; report success only after exact verification.
 * Honor cancellation between operations, never retry failed writes.
 * Failure after writes begin may leave incomplete boot code; no rollback
 * or atomicity is promised. No filesystem or EFI installation is performed.
 * Return zero or negative errno. All inputs remain caller-owned.
 */
int ventoy_android_install_bootloader(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    bool explicitly_authorized);

/* Target compatibility API: validate a sector-aligned core starting exactly
 * at LBA 1 (MBR) or 34 (GPT), ending no later than LBA 2048 exclusive.
 * Require the GPT bootstrap and core patch bytes at the offsets above.
 * Validate the supplied identity policy and reject an all-zero new UUID.
 * Installation uses the supplied UUID; update reads and preserves the
 * existing UUID and LBAs 2040..2047 before publishing bootstrap code. Verification must compare
 * against the effective per-device bootstrap, not the raw release template.
 * These identity-aware entry points are implemented in ventoy_bootloader.c.
 * Callers must supply a validated identity policy.
 */
int ventoy_android_validate_boot_assets_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    const ventoy_android_boot_identity *identity);

int ventoy_android_install_bootloader_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    const ventoy_android_boot_identity *identity,
    bool explicitly_authorized);

#ifdef __cplusplus
}
#endif
#endif
