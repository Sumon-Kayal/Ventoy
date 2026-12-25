/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_format.h"
#include "ventoy_exfat_upcase.h"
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

/* Sector serializers shared by the formatter and verifier. */
static void put16(uint8_t *p, uint16_t n) {
    p[0] = (uint8_t)n;
    p[1] = (uint8_t)(n >> 8);
}
static void put32(uint8_t *p, uint32_t n) {
    put16(p, (uint16_t)n);
    put16(p + 2, (uint16_t)(n >> 16));
}
static void put64(uint8_t *p, uint64_t n) {
    put32(p, (uint32_t)n);
    put32(p + 4, (uint32_t)(n >> 32));
}
static unsigned shift_for(uint32_t n) {
    unsigned shift = 0;
    while (n > 1) { n >>= 1; ++shift; }
    return shift;
}
static uint32_t checksum_byte(uint32_t sum, uint8_t b) {
    return ((sum >> 1) | (sum << 31)) + b;
}
static void boot_region(const ventoy_android_exfat_layout *l,
                        const ventoy_android_format_options *o,
                        uint8_t region[12][512]) {
    memset(region, 0, 12 * 512);
    uint8_t *b = region[0];
    b[0] = 0xeb; b[1] = 0x76; b[2] = 0x90;
    memcpy(b + 3, "EXFAT   ", 8);
    put64(b + 64, l->partition_start);
    put64(b + 72, l->partition_sectors);
    put32(b + 80, l->fat_offset);
    put32(b + 84, l->fat_sectors);
    put32(b + 88, l->cluster_heap_offset);
    put32(b + 92, l->cluster_count);
    put32(b + 96, l->root_first_cluster);
    put32(b + 100, o->volume_serial);
    put16(b + 104, 0x0100);
    b[108] = 9;
    b[109] = (uint8_t)shift_for(l->sectors_per_cluster);
    b[110] = 1;
    b[111] = 0x80;
    b[112] = (uint8_t)(((uint64_t)(l->root_first_cluster - 1) * 100) /
                       l->cluster_count);
    memset(b + 120, 0xf4, 390);
    b[510] = 0x55; b[511] = 0xaa;
    for (unsigned i = 1; i <= 8; ++i)
        put32(region[i] + 508, UINT32_C(0xaa550000));
    uint32_t sum = 0;
    for (unsigned s = 0; s < 11; ++s)
        for (unsigned i = 0; i < 512; ++i) {
            if (!s && (i == 106 || i == 107 || i == 112)) continue;
            sum = checksum_byte(sum, region[s][i]);
        }
    for (unsigned i = 0; i < 512; i += 4) put32(region[11] + i, sum);
}
static void fat_sector(const ventoy_android_exfat_layout *l,
                       uint32_t index, uint8_t out[512]) {
    memset(out, 0, 512);
    for (unsigned i = 0; i < 128; ++i) {
        uint64_t cluster = (uint64_t)index * 128 + i;
        uint32_t value = 0;
        if (!cluster) value = UINT32_C(0xfffffff8);
        else if (cluster == 1) value = UINT32_MAX;
        else if (cluster <= l->root_first_cluster) {
            if (cluster + 1 == l->upcase_first_cluster ||
                cluster + 1 == l->root_first_cluster ||
                cluster == l->root_first_cluster) value = UINT32_MAX;
            else value = (uint32_t)(cluster + 1);
        }
        put32(out + i * 4, value);
    }
}
static void bitmap_sector(const ventoy_android_exfat_layout *l,
                          uint64_t index, uint8_t out[512]) {
    memset(out, 0, 512);
    uint64_t used = l->root_first_cluster - 1;
    uint64_t first = index * 4096;
    if (first >= used) return;
    uint64_t bits = used - first;
    if (bits > 4096) bits = 4096;
    memset(out, 0xff, (size_t)(bits / 8));
    if (bits % 8) out[bits / 8] = (uint8_t)((1u << (bits % 8)) - 1);
}
static void upcase_sector(const uint8_t *table, uint64_t index,
                          uint8_t out[512]) {
    memset(out, 0, 512);
    uint64_t offset = index * 512;
    if (offset >= VENTOY_ANDROID_EXFAT_UPCASE_SIZE) return;
    size_t count = VENTOY_ANDROID_EXFAT_UPCASE_SIZE - (size_t)offset;
    if (count > 512) count = 512;
    memcpy(out, table + (size_t)offset, count);
}
static void root_sector(const ventoy_android_exfat_layout *l,
                        const ventoy_android_format_options *o,
                        uint8_t out[512]) {
    memset(out, 0, 512);
    uint8_t *entry = out;
    if (o->label_length) {
        entry[0] = 0x83;
        entry[1] = (uint8_t)o->label_length;
        for (size_t i = 0; i < o->label_length; ++i)
            put16(entry + 2 + i * 2, o->label[i]);
        entry += 32;
    }
    entry[0] = 0x81;
    put32(entry + 20, l->bitmap_first_cluster);
    put64(entry + 24, ceil_div(l->cluster_count, 8));
    entry += 32;
    entry[0] = 0x82;
    put32(entry + 4, VENTOY_ANDROID_EXFAT_UPCASE_CHECKSUM);
    put32(entry + 20, l->upcase_first_cluster);
    put64(entry + 24, VENTOY_ANDROID_EXFAT_UPCASE_SIZE);
}

/* Keep serializers exercised by a shared internal metadata traversal.
 * A later change will supply authorized write and read-only compare sinks.
 * The traversal emits partition-relative sectors, never user data clusters. */
typedef int (*metadata_sink)(void *, uint64_t, const uint8_t *);
static inline int emit_metadata(const ventoy_android_exfat_layout *l,
                                const ventoy_android_format_options *o,
                                metadata_sink sink, void *context) {
    const uint8_t *table = ventoy_android_exfat_upcase_data();
    if (!table) return -EIO;
    uint8_t region[12][512], sector[512];
    boot_region(l, o, region);
    int rc;
    for (unsigned i = 0; i < 24; ++i) {
        rc = sink(context, i, region[i % 12]);
        if (rc) return rc;
    }
    for (uint32_t i = 0; i < l->fat_sectors; ++i) {
        fat_sector(l, i, sector);
        rc = sink(context, (uint64_t)l->fat_offset + i, sector);
        if (rc) return rc;
    }
    uint64_t spc = l->sectors_per_cluster;
    uint64_t bitmap_count = (uint64_t)(l->upcase_first_cluster - 2) * spc;
    uint64_t upcase_count = (uint64_t)(l->root_first_cluster -
                                      l->upcase_first_cluster) * spc;
    uint64_t pos = l->cluster_heap_offset;
    for (uint64_t i = 0; i < bitmap_count; ++i) {
        bitmap_sector(l, i, sector);
        rc = sink(context, pos++, sector);
        if (rc) return rc;
    }
    for (uint64_t i = 0; i < upcase_count; ++i) {
        upcase_sector(table, i, sector);
        rc = sink(context, pos++, sector);
        if (rc) return rc;
    }
    root_sector(l, o, sector);
    for (uint64_t i = 0; i < spc; ++i) {
        rc = sink(context, pos++, sector);
        if (rc) return rc;
        if (!i) memset(sector, 0, sizeof sector);
    }
    return 0;
}

#define FORMAT_BATCH_SECTORS 32u
typedef struct {
    const ventoy_android_block_io *io;
    const ventoy_android_exfat_layout *layout;
    uint64_t first;
    uint32_t count;
    uint8_t data[FORMAT_BATCH_SECTORS][512];
} format_writer;

static int flush_batch(format_writer *w) {
    if (!w->count) return 0;
    if (w->first >= w->layout->partition_sectors ||
        w->count > w->layout->partition_sectors - w->first)
        return -ERANGE;
    uint64_t lba = w->layout->partition_start + w->first;
    int rc = ventoy_android_write(w->io, lba, w->count, w->data);
    if (rc) return rc;
    rc = ventoy_android_flush(w->io);
    if (rc) return rc;
    uint8_t actual[512];
    for (uint32_t i = 0; i < w->count; ++i) {
        rc = ventoy_android_read(w->io, lba + i, 1, actual);
        if (rc) return rc;
        if (memcmp(actual, w->data[i], sizeof actual)) return -EIO;
    }
    w->count = 0;
    return 0;
}

static int write_metadata_sector(void *context, uint64_t relative,
                                 const uint8_t *sector) {
    format_writer *w = context;
    if (relative >= w->layout->partition_sectors) return -ERANGE;
    if (w->io->cancelled && w->io->cancelled(w->io->context))
        return -ECANCELED;
    if (w->count && (w->count == FORMAT_BATCH_SECTORS ||
        relative != w->first + w->count)) {
        int rc = flush_batch(w);
        if (rc) return rc;
    }
    if (!w->count) w->first = relative;
    memcpy(w->data[w->count++], sector, 512);
    return 0;
}

static int check_existing_layout(const ventoy_android_block_io *io,
                                 const ventoy_android_partition_plan *plan) {
    ventoy_android_disk_layout actual;
    int rc = ventoy_android_inspect_layout(io, &actual);
    if (rc) return rc;
    const ventoy_android_disk_layout *expected = &plan->layout;
    if (actual.style != expected->style ||
        actual.data_start != expected->data_start ||
        actual.data_sectors != expected->data_sectors ||
        actual.efi_start != expected->efi_start ||
        actual.efi_sectors != expected->efi_sectors ||
        actual.reserved_tail_sectors != expected->reserved_tail_sectors)
        return -EINVAL;
    return 0;
}

int ventoy_android_format_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options,
    bool explicitly_authorized) {
    if (!explicitly_authorized) return -EPERM;
    ventoy_android_exfat_layout layout;
    int rc = ventoy_android_plan_exfat(io, plan, options, &layout);
    if (rc) return rc;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    if (!ventoy_android_exfat_upcase_data()) return -EIO;
    rc = check_existing_layout(io, plan);
    if (rc) return rc;
    format_writer writer = { .io = io, .layout = &layout };
    rc = emit_metadata(&layout, options, write_metadata_sector, &writer);
    if (rc) return rc;
    rc = flush_batch(&writer);
    if (rc) return rc;
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    return 0;
}

typedef struct {
    const ventoy_android_block_io *io;
    const ventoy_android_exfat_layout *layout;
} format_reader;

/* Compare the complete freshly formatted metadata, including both boot
 * checksums, FAT chains, bitmap, upcase contents and directory padding.
 * This deliberately requires the exact empty-volume representation. */
static int verify_metadata_sector(void *context, uint64_t relative,
                                  const uint8_t *expected) {
    const format_reader *reader = context;
    if (relative >= reader->layout->partition_sectors) return -ERANGE;
    if (reader->io->cancelled &&
        reader->io->cancelled(reader->io->context)) return -ECANCELED;
    uint8_t actual[512];
    int rc = ventoy_android_read(reader->io,
        reader->layout->partition_start + relative, 1, actual);
    if (rc) return rc;
    return memcmp(actual, expected, sizeof actual) ? -EIO : 0;
}

int ventoy_android_verify_exfat(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_format_options *options) {
    ventoy_android_exfat_layout layout;
    int rc = ventoy_android_plan_exfat(io, plan, options, &layout);
    if (rc) return rc;
    if (!io->read) return -ENOSYS;
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    if (!ventoy_android_exfat_upcase_data()) return -EIO;
    rc = check_existing_layout(io, plan);
    if (rc) return rc;
    format_reader reader = { .io = io, .layout = &layout };
    rc = emit_metadata(&layout, options, verify_metadata_sector, &reader);
    if (rc) return rc;
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    return 0;
}
