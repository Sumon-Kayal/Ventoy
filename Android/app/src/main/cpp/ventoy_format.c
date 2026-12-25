/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_format.h"
#include <errno.h>
#include <string.h>

#define EXFAT_MAX_CLUSTERS UINT32_C(0xfffffff5)
#define EXFAT_MAX_CLUSTER_SECTORS UINT32_C(65536)
#define EXFAT_UPCASE_BYTES UINT64_C(5836)
#define EXFAT_FAT_OFFSET UINT64_C(128)

static uint64_t ceil_div(uint64_t n, uint64_t d) {
    return n / d + (n % d != 0);
}

static bool valid_label(const ventoy_android_format_options *options) {
    if (options->label_length > VENTOY_ANDROID_EXFAT_LABEL_MAX) return false;
    for (size_t i = 0; i < options->label_length; ++i) {
        uint16_t c = options->label[i];
        if (c < 0x20 || c == 0x22 || c == 0x2a || c == 0x2f ||
            c == 0x3a || c == 0x3c || c == 0x3e || c == 0x3f ||
            c == 0x5c || c == 0x7c) return false;
        if (c >= 0xd800 && c <= 0xdbff) {
            if (++i == options->label_length) return false;
            c = options->label[i];
            if (c < 0xdc00 || c > 0xdfff) return false;
        } else if (c >= 0xdc00 && c <= 0xdfff) {
            return false;
        }
    }
    return true;
}

static uint32_t default_cluster_sectors(uint64_t sectors) {
    if (sectors <= UINT64_C(1048576)) return 8;
    if (sectors <= UINT64_C(67108864)) return 64;
    return 256;
}

static int calculate(uint64_t sectors, uint32_t spc,
                     ventoy_android_exfat_layout *out) {
    if (sectors <= EXFAT_FAT_OFFSET) return -ENOSPC;
    /* Find the smallest FAT that can address the cluster heap remaining
     * after FAT placement and cluster alignment. The predicate is monotonic. */
    uint64_t low = 1;
    uint64_t high = ceil_div((uint64_t)EXFAT_MAX_CLUSTERS + 2, 128);
    while (low < high) {
        uint64_t mid = low + (high - low) / 2;
        uint64_t heap = ceil_div(EXFAT_FAT_OFFSET + mid, spc) * spc;
        uint64_t clusters = heap < sectors ? (sectors - heap) / spc : 0;
        if (clusters <= mid * 128 - 2) high = mid;
        else low = mid + 1;
    }
    uint64_t heap = ceil_div(EXFAT_FAT_OFFSET + low, spc) * spc;
    if (heap >= sectors) return -ENOSPC;
    uint64_t clusters = (sectors - heap) / spc;
    if (clusters > EXFAT_MAX_CLUSTERS || clusters > low * 128 - 2 ||
        heap > UINT32_MAX || low > UINT32_MAX) return -ERANGE;
    uint64_t cluster_bytes = (uint64_t)spc * 512;
    uint64_t bitmap_clusters = ceil_div(ceil_div(clusters, 8), cluster_bytes);
    uint64_t upcase_clusters = ceil_div(EXFAT_UPCASE_BYTES, cluster_bytes);
    uint64_t used = bitmap_clusters + upcase_clusters + 1;
    if (used >= clusters) return -ENOSPC;
    out->sectors_per_cluster = spc;
    out->fat_offset = (uint32_t)EXFAT_FAT_OFFSET;
    out->fat_sectors = (uint32_t)low;
    out->cluster_heap_offset = (uint32_t)heap;
    out->cluster_count = (uint32_t)clusters;
    out->bitmap_first_cluster = 2;
    out->upcase_first_cluster = (uint32_t)(2 + bitmap_clusters);
    out->root_first_cluster = (uint32_t)(2 + bitmap_clusters + upcase_clusters);
    return 0;
}

int ventoy_android_plan_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options,
    ventoy_android_exfat_layout *layout) {
    if (!layout) return -EINVAL;
    memset(layout, 0, sizeof *layout);
    int rc = ventoy_android_validate_partition_plan(io, plan);
    if (rc) return rc;
    if (!options || !valid_label(options)) return -EINVAL;
    uint32_t spc = options->sectors_per_cluster;
    if (spc && (spc > EXFAT_MAX_CLUSTER_SECTORS || (spc & (spc - 1))))
        return -EINVAL;
    if (!spc) spc = default_cluster_sectors(plan->layout.data_sectors);
    ventoy_android_exfat_layout result = {
        .partition_start = plan->layout.data_start,
        .partition_sectors = plan->layout.data_sectors
    };
    for (;;) {
        rc = calculate(result.partition_sectors, spc, &result);
        if (!rc) break;
        if (options->sectors_per_cluster || rc != -ERANGE ||
            spc == EXFAT_MAX_CLUSTER_SECTORS) return rc;
        spc *= 2;
    }
    *layout = result;
    return 0;
}

/* Metadata serialization, authorized formatting and read-only verification
 * are intentionally deferred until the standard upcase asset is integrated. */
