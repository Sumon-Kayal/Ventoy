/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_BOOTLOADER_H
#define VENTOY_ANDROID_BOOTLOADER_H

#include <stddef.h>
#include <stdbool.h>
#include "ventoy_partition.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    /* Borrowed, immutable, trusted Ventoy release assets.
     * The MBR template is exactly one 512-byte sector.
     * core_image contains the scheme-specific, prepared boot-region image.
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

#ifdef __cplusplus
}
#endif
#endif
