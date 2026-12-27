/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_PARTITION_H
#define VENTOY_ANDROID_PARTITION_H

#include <stdbool.h>
#include "ventoy_disk.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    ventoy_android_partition_style style;
    uint64_t reserved_tail_sectors;
    /* Select the EFI system partition type rather than basic data. */
    bool efi_system_type;
} ventoy_android_partition_options;

typedef struct {
    uint64_t disk_sectors;
    ventoy_android_disk_layout layout;
    bool efi_system_type;
} ventoy_android_partition_plan;

/* Compute a canonical Ventoy layout without performing any I/O.
 * Only 512-byte logical sectors are supported. Reserve space excludes
 * GPT backup metadata. Validate capacity, arithmetic, alignment and
 * partition-style limits before returning a plan.
 * Return zero or negative errno; clear non-NULL plan on failure.
 */
int ventoy_android_plan_partitions(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_options *options,
    ventoy_android_partition_plan *plan);

/* Revalidate the plan against the current device geometry without writes.
 * Reject inconsistent or noncanonical plans and unsupported disk sizes.
 */
int ventoy_android_validate_partition_plan(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan);

/* Validate existing installation geometry, including later data starts. */
int ventoy_android_validate_existing_partition_plan(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan);

/* Internal destructive operation. The caller must hold exclusive logical
 * access to the same device whose identity and capacity were confirmed.
 * Authorization must be explicit and current; false must reject all writes.
 * Validate the complete plan and required callbacks before any write.
 * Generate MBR or protective MBR plus primary and backup GPT metadata,
 * using caller-supplied unique disk/partition identifiers for GPT.
 * GUID arrays contain raw 16-byte on-disk representations.
 * Reject zero or duplicate GPT identifiers. MBR may ignore GUID arguments.
 * Preserve sectors outside the partition metadata ranges; this does not
 * install boot code, format filesystems, or install Ventoy assets.
 * Flush and read back metadata before reporting success.
 * Honor cancellation between operations; never replay failed writes.
 * A failure after writing begins may leave partially modified metadata;
 * no rollback or atomicity is promised. Return zero or negative errno.
 * The caller retains ownership of io, plan and identifier arrays.
 */
int ventoy_android_write_partitions(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const uint8_t disk_guid[16],
    const uint8_t data_guid[16],
    const uint8_t efi_guid[16],
    bool explicitly_authorized);

#ifdef __cplusplus
}
#endif
#endif
