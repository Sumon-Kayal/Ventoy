/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_partition.h"
#include <assert.h>
#include <errno.h>
#include <string.h>

#define SECTORS UINT64_C(131072)
typedef struct {
    uint8_t head[34][512], tail[33][512];
    unsigned reads, writes, flushes;
    unsigned fail_write, fail_flush, cancel_after;
    bool corrupt_readback;
} fixture;

static uint8_t *sector(fixture *f, uint64_t lba) {
    if (lba < 34) return f->head[lba];
    if (lba >= SECTORS - 33 && lba < SECTORS)
        return f->tail[lba - (SECTORS - 33)];
    return NULL;
}
static int read_disk(void *ctx, uint64_t lba, uint32_t count, void *buffer) {
    fixture *f = ctx;
    ++f->reads;
    for (uint32_t i = 0; i < count; ++i) {
        uint8_t *p = sector(f, lba + i);
        if (!p) return -ERANGE;
        memcpy((uint8_t *)buffer + i * 512, p, 512);
    }
    if (f->corrupt_readback && f->writes)
        ((uint8_t *)buffer)[0] ^= 1;
    return 0;
}
static int write_disk(void *ctx, uint64_t lba, uint32_t count, const void *buffer) {
    fixture *f = ctx;
    if (++f->writes == f->fail_write) return -EIO;
    for (uint32_t i = 0; i < count; ++i) {
        uint8_t *p = sector(f, lba + i);
        if (!p) return -ERANGE;
        memcpy(p, (const uint8_t *)buffer + i * 512, 512);
    }
    return 0;
}
static int flush_disk(void *ctx) {
    fixture *f = ctx;
    return ++f->flushes == f->fail_flush ? -EIO : 0;
}
static int cancelled(void *ctx) {
    fixture *f = ctx;
    return f->cancel_after && f->writes >= f->cancel_after;
}
static const uint8_t disk_id[16] = {1}, data_id[16] = {2}, efi_id[16] = {3};
static int write_plan(const ventoy_android_block_io *io,
                      const ventoy_android_partition_plan *p, bool authorized) {
    return ventoy_android_write_partitions(io, p, disk_id, data_id, efi_id, authorized);
}
static uint32_t le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
        ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static uint32_t crc32(const uint8_t *p, size_t n) {
    uint32_t c = UINT32_MAX;
    while (n--) {
        c ^= *p++;
        for (unsigned i = 0; i < 8; ++i)
            c = (c & 1) ? (c >> 1) ^ UINT32_C(0xedb88320) : c >> 1;
    }
    return ~c;
}
static void check_header(const uint8_t *header, const uint8_t *entries) {
    uint8_t copy[92];
    assert(!memcmp(header, "EFI PART", 8));
    assert(le32(header + 12) == sizeof copy);
    memcpy(copy, header, sizeof copy);
    memset(copy + 16, 0, 4);
    assert(crc32(copy, sizeof copy) == le32(header + 16));
    assert(crc32(entries, 16384) == le32(header + 88));
}
static void check_layout(const ventoy_android_block_io *io,
                         const ventoy_android_partition_plan *p) {
    ventoy_android_disk_layout actual;
    assert(ventoy_android_inspect_layout(io, &actual) == 0);
    assert(actual.style == p->layout.style);
    assert(actual.data_start == p->layout.data_start);
    assert(actual.data_sectors == p->layout.data_sectors);
    assert(actual.efi_start == p->layout.efi_start);
    assert(actual.efi_sectors == p->layout.efi_sectors);
    assert(actual.reserved_tail_sectors == p->layout.reserved_tail_sectors);
}
int main(void) {
    static fixture f;
    ventoy_android_block_io io = {
        .context = &f, .sector_count = SECTORS, .sector_size = 512,
        .read = read_disk, .write = write_disk, .flush = flush_disk,
        .cancelled = cancelled
    };
    ventoy_android_partition_options options = {
        .style = VENTOY_ANDROID_MBR, .reserved_tail_sectors = 2049,
        .efi_system_type = true
    };
    ventoy_android_partition_plan p;
    assert(ventoy_android_plan_partitions(&io, &options, &p) == 0);
    assert(!f.reads && !f.writes);
    assert(p.layout.efi_start % 8 == 0);
    assert(p.layout.reserved_tail_sectors >= 2049 &&
           p.layout.reserved_tail_sectors < 2057);
    assert(ventoy_android_validate_partition_plan(&io, &p) == 0);
    assert(write_plan(&io, &p, false) == -EPERM && !f.writes);
    f.head[0][0] = 0x42;
    assert(write_plan(&io, &p, true) == 0);
    assert(f.writes == 1 && f.flushes == 1);
    assert(f.head[0][0] == 0x42 && f.head[0][450] == 7 &&
           f.head[0][466] == 0xef);
    check_layout(&io, &p);

    memset(&f, 0, sizeof f);
    options.style = VENTOY_ANDROID_GPT;
    assert(ventoy_android_plan_partitions(&io, &options, &p) == 0);
    assert(p.layout.efi_start % 8 == 0);
    assert(p.layout.reserved_tail_sectors >= 2049 &&
           p.layout.reserved_tail_sectors < 2057);
    assert(ventoy_android_write_partitions(&io, &p, disk_id, disk_id, efi_id, true) == -EINVAL);
    assert(ventoy_android_write_partitions(&io, &p, NULL, data_id, efi_id, true) == -EINVAL);
    const uint8_t zero[16] = {0};
    assert(ventoy_android_write_partitions(&io, &p, zero, data_id, efi_id, true) == -EINVAL);
    assert(!f.writes);
    assert(write_plan(&io, &p, true) == 0);
    assert(f.writes == 5 && f.flushes == 5);
    assert(f.head[0][450] == 0xee);
    check_header(f.head[1], (const uint8_t *)f.head + 1024);
    check_header(f.tail[32], (const uint8_t *)f.tail);
    assert(!memcmp((const uint8_t *)f.head + 1024, f.tail, 16384));
    check_layout(&io, &p);
    f.tail[32][16] ^= 1;
    ventoy_android_disk_layout actual;
    assert(ventoy_android_inspect_layout(&io, &actual) != 0);
    f.tail[32][16] ^= 1;
    f.head[1][16] ^= 1;
    assert(ventoy_android_inspect_layout(&io, &actual) != 0);
    f.head[1][16] ^= 1;
    f.tail[0][0] ^= 1;
    assert(ventoy_android_inspect_layout(&io, &actual) != 0);
    f.tail[0][0] ^= 1;
    check_layout(&io, &p);

    ventoy_android_partition_plan bad = p;
    bad.layout.efi_start++;
    unsigned writes = f.writes;
    assert(write_plan(&io, &bad, true) != 0 && f.writes == writes);
    io.sector_size = 4096;
    assert(ventoy_android_plan_partitions(&io, &options, &bad) != 0);
    io.sector_size = 512;
    io.sector_count = 4096;
    assert(ventoy_android_plan_partitions(&io, &options, &bad) != 0);
    io.sector_count = UINT64_C(0x100000001);
    options.style = VENTOY_ANDROID_MBR;
    assert(ventoy_android_plan_partitions(&io, &options, &bad) != 0);
    io.sector_count = SECTORS;
    assert(ventoy_android_plan_partitions(&io, &options, &bad) == 0);
    assert(write_plan(&io, &bad, false) == -EPERM && f.writes == writes);
    assert(write_plan(&io, &bad, true) == 0 && f.writes > writes);
    check_layout(&io, &bad);
    const uint8_t blank[512]={0};
    for(unsigned i=1;i<34;++i) assert(!memcmp(f.head[i],blank,512));
    for(unsigned i=0;i<33;++i) assert(!memcmp(f.tail[i],blank,512));

    /* A protective MBR alone is enough to invalidate stale canonical GPT
     * metadata during an explicitly authorized MBR reinstall. */
    memset(&f, 0, sizeof f);
    f.head[0][0] = 0x42;
    f.head[0][450] = 0xee;
    f.head[1][0] = 0x33;
    f.tail[0][0] = 0x44;
    assert(write_plan(&io, &bad, true) == 0);
    assert(f.head[0][0] == 0x42);
    for (unsigned i = 1; i < 34; ++i) assert(!memcmp(f.head[i], blank, 512));
    for (unsigned i = 0; i < 33; ++i) assert(!memcmp(f.tail[i], blank, 512));
    check_layout(&io, &bad);

    memset(&f, 0, sizeof f);
    f.fail_write = 2;
    assert(write_plan(&io, &p, true) == -EIO);
    assert(f.writes == 2 && f.flushes == 1);
    memset(&f, 0, sizeof f);
    f.fail_flush = 1;
    assert(write_plan(&io, &p, true) == -EIO);
    assert(f.writes == 1 && f.flushes == 1);
    memset(&f, 0, sizeof f);
    f.corrupt_readback = true;
    assert(write_plan(&io, &p, true) == -EIO);
    assert(f.writes == 1 && f.flushes == 1);
    memset(&f, 0, sizeof f);
    f.cancel_after = 1;
    assert(write_plan(&io, &p, true) == -ECANCELED);
    assert(f.writes == 1 && f.flushes == 1);
    memset(&f, 0, sizeof f);
    io.flush = NULL;
    assert(write_plan(&io, &p, true) == -ENOSYS && !f.writes);
    return 0;
}
