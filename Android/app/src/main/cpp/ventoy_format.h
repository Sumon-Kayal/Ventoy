/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_FORMAT_H
#define VENTOY_ANDROID_FORMAT_H

#include <stddef.h>
#include <stdbool.h>
#include "ventoy_partition.h"

#ifdef __cplusplus
extern "C" {
#endif

#define VENTOY_ANDROID_EXFAT_LABEL_MAX 11

typedef struct {
    /* Zero selects a capacity-appropriate cluster size. Otherwise use a
     * power-of-two number of 512-byte sectors within exFAT limits. */
    uint32_t sectors_per_cluster;
    /* UTF-16 code units, not NUL-terminated. Zero length means no label.
     * Reject forbidden characters, embedded NUL and malformed surrogates. */
    uint16_t label[VENTOY_ANDROID_EXFAT_LABEL_MAX];
    size_t label_length;
    /* Caller-supplied volume serial number. */
    uint32_t volume_serial;
} ventoy_android_format_options;

typedef struct {
    uint64_t partition_start;
    uint64_t partition_sectors;
    uint32_t sectors_per_cluster;
    uint32_t fat_offset;
    uint32_t fat_sectors;
    uint32_t cluster_heap_offset;
    uint32_t cluster_count;
    uint32_t bitmap_first_cluster;
    uint32_t upcase_first_cluster;
    uint32_t root_first_cluster;
} ventoy_android_exfat_layout;

/* Calculate and validate an exFAT layout without disk I/O.
 * Require a valid canonical Ventoy partition plan and 512-byte sectors.
 * All filesystem extents must fit entirely within the data partition.
 * Account for main and backup boot regions, FAT, allocation bitmap,
 * standard upcase table and root directory. Reject arithmetic overflow,
 * unsupported geometry and invalid labels. Clear non-NULL output on
 * failure. Return zero or negative errno.
 */
int ventoy_android_plan_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options,
    ventoy_android_exfat_layout *layout);

/* Internal destructive quick-format operation for the data partition only.
 * Require explicit current authorization, exclusive access to the confirmed
 * device, and matching on-disk partition geometry before any write.
 * Validate options, layout and required callbacks before modifying media.
 * Initialize exFAT boot regions, checksums, FAT, allocation bitmap,
 * standard upcase table and root directory including optional volume label.
 * Do not overwrite bootloader, EFI partition, reserved tail or GPT metadata.
 * Flush and verify written metadata, honor cancellation between operations,
 * and never automatically replay failed writes.
 * Quick format does not securely erase old file contents. Failure after
 * writing begins can leave an incomplete filesystem; no rollback promised.
 * Return zero or negative errno.
 */
int ventoy_android_format_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options,
    bool explicitly_authorized);

/* Read-only verification of a newly formatted empty exFAT volume against
 * the supplied plan and options. Check both boot regions and checksums,
 * geometry, FAT chains, allocation bitmap, upcase table and root entries.
 * Honor cancellation and propagate read errors. No repairs or writes.
 * This is not a general-purpose filesystem checker or bootability test.
 * Return zero or negative errno.
 */
int ventoy_android_verify_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options);

#ifdef __cplusplus
}
#endif
#endif
