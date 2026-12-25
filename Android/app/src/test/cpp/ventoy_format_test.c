/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_format.h"
#include "../../main/cpp/ventoy_exfat_upcase.h"
#include <assert.h>
#include <errno.h>
#include <string.h>

#define SECTORS UINT64_C(131072)
static uint8_t disk[131072][512];
typedef struct {
    uint64_t start, count;
    unsigned writes, flushes, fail_write, fail_flush, cancel_after;
    bool restrict_writes, corrupt;
} fixture;
static fixture f;
static int rd(void *ctx, uint64_t lba, uint32_t count, void *buffer) {
    fixture *d = ctx;
    if (lba >= SECTORS || count > SECTORS - lba) return -ERANGE;
    memcpy(buffer, disk + lba, (size_t)count * 512);
    if (d->corrupt && d->writes) ((uint8_t *)buffer)[0] ^= 1;
    return 0;
}
static int wr(void *ctx, uint64_t lba, uint32_t count, const void *buffer) {
    fixture *d = ctx;
    if (lba >= SECTORS || count > SECTORS - lba) return -ERANGE;
    if (d->restrict_writes) {
        assert(lba >= d->start && lba - d->start < d->count);
        assert(count <= d->count - (lba - d->start));
        assert(count <= 32);
    }
    if (++d->writes == d->fail_write) return -EIO;
    memcpy(disk + lba, buffer, (size_t)count * 512);
    return 0;
}
static int flush(void *ctx) {
    fixture *d = ctx;
    return ++d->flushes == d->fail_flush ? -EIO : 0;
}
static int cancelled(void *ctx) {
    fixture *d = ctx;
    return d->cancel_after && d->writes >= d->cancel_after;
}
static ventoy_android_block_io io = {
    .context = &f, .sector_count = SECTORS, .sector_size = 512,
    .read = rd, .write = wr, .flush = flush, .cancelled = cancelled
};
static ventoy_android_partition_plan plan;
static ventoy_android_format_options opt;
static ventoy_android_exfat_layout layout;
static uint32_t le32(const uint8_t *p) {
    return (uint32_t)p[0] | (uint32_t)p[1] << 8 |
           (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}
static uint64_t le64(const uint8_t *p) {
    return le32(p) | (uint64_t)le32(p + 4) << 32;
}
static void setup(ventoy_android_partition_style style) {
    memset(disk, 0, sizeof disk);
    memset(&f, 0, sizeof f);
    ventoy_android_partition_options p = {
        .style = style, .reserved_tail_sectors = 2048, .efi_system_type = true
    };
    const uint8_t a[16] = {1}, b[16] = {2}, c[16] = {3};
    assert(!ventoy_android_plan_partitions(&io, &p, &plan));
    assert(!ventoy_android_write_partitions(&io, &plan, a, b, c, true));
    f.writes = f.flushes = 0;
    f.start = plan.layout.data_start;
    f.count = plan.layout.data_sectors;
    f.restrict_writes = true;
    opt = (ventoy_android_format_options){
        .label = {'V','e','n','t','o','y'}, .label_length = 6,
        .volume_serial = 0x12345678
    };
    assert(!ventoy_android_plan_exfat(&io, &plan, &opt, &layout));
}
static void geometry(void) {
    setup(VENTOY_ANDROID_MBR);
    assert(layout.sectors_per_cluster == 8);
    assert(layout.cluster_heap_offset % 8 == 0);
    assert(layout.cluster_heap_offset >= layout.fat_offset + layout.fat_sectors);
    assert((uint64_t)layout.fat_sectors * 128 >= (uint64_t)layout.cluster_count + 2);
    assert((uint64_t)layout.cluster_heap_offset +
           (uint64_t)layout.cluster_count * 8 <= layout.partition_sectors);
    opt.sectors_per_cluster = 16;
    assert(!ventoy_android_plan_exfat(&io, &plan, &opt, &layout));
    assert(layout.sectors_per_cluster == 16);
    opt.sectors_per_cluster = 3;
    assert(ventoy_android_plan_exfat(&io, &plan, &opt, &layout) == -EINVAL);
    assert(!layout.cluster_count);
    opt.sectors_per_cluster = 131072;
    assert(ventoy_android_plan_exfat(&io, &plan, &opt, &layout) == -EINVAL);
    opt.sectors_per_cluster = 0;
    opt.label_length = 12;
    assert(ventoy_android_plan_exfat(&io, &plan, &opt, &layout) == -EINVAL);
    opt.label_length = 1;
    const uint16_t invalid[] = {0, '/', 0x1f, 0xd800, 0xdc00};
    for (size_t i = 0; i < sizeof invalid / sizeof invalid[0]; ++i) {
        opt.label[0] = invalid[i];
        assert(ventoy_android_plan_exfat(&io, &plan, &opt, &layout) == -EINVAL);
    }
    opt.label_length = 2; opt.label[0] = 0xd83d; opt.label[1] = 0xde00;
    assert(!ventoy_android_plan_exfat(&io, &plan, &opt, &layout));
    assert(!f.writes);
    const uint8_t *table = ventoy_android_exfat_upcase_data();
    assert(table);
    uint8_t copy[VENTOY_ANDROID_EXFAT_UPCASE_SIZE];
    memcpy(copy, table, sizeof copy);
    assert(ventoy_android_exfat_upcase_valid(copy, sizeof copy));
    copy[0] ^= 1;
    assert(!ventoy_android_exfat_upcase_valid(copy, sizeof copy));
    assert(!ventoy_android_exfat_upcase_valid(table, sizeof copy - 1));
}
static void boot_check(uint64_t start) {
    uint32_t sum = 0;
    for (unsigned s = 0; s < 11; ++s)
        for (unsigned i = 0; i < 512; ++i) {
            if (!s && (i == 106 || i == 107 || i == 112)) continue;
            sum = ((sum >> 1) | (sum << 31)) + disk[start+s][i];
        }
    for (unsigned i = 0; i < 512; i += 4)
        assert(le32(disk[start+11]+i) == sum);
}
static uint64_t cluster_lba(uint32_t cluster) {
    return f.start + layout.cluster_heap_offset +
           (uint64_t)(cluster - 2) * layout.sectors_per_cluster;
}
static uint32_t fat_entry(uint32_t cluster) {
    return le32(disk[f.start + layout.fat_offset + cluster/128] + (cluster%128)*4);
}
static void valid_format(ventoy_android_partition_style style) {
    setup(style);
    uint8_t mbr[512], backup[512];
    memcpy(mbr, disk[0], 512);
    memcpy(backup, disk[SECTORS-1], 512);
    disk[f.start-1][0] = 0x61;
    disk[f.start+f.count][0] = 0x62;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, false) == -EPERM);
    assert(!f.writes);
    assert(!ventoy_android_format_exfat(&io, &plan, &opt, true));
    assert(f.writes && f.writes == f.flushes);
    assert(!memcmp(mbr, disk[0], 512));
    assert(!memcmp(backup, disk[SECTORS-1], 512));
    assert(disk[f.start-1][0] == 0x61 && disk[f.start+f.count][0] == 0x62);
    assert(!memcmp(disk[f.start]+3, "EXFAT   ", 8));
    assert(le64(disk[f.start]+64) == f.start);
    assert(le64(disk[f.start]+72) == f.count);
    assert(le32(disk[f.start]+96) == layout.root_first_cluster);
    assert(le32(disk[f.start]+100) == opt.volume_serial);
    assert(!memcmp(disk+f.start, disk+f.start+12, 12*512));
    boot_check(f.start); boot_check(f.start+12);
    assert(fat_entry(0) == 0xfffffff8u && fat_entry(1) == UINT32_MAX);
    for (uint32_t i = 2; i <= layout.root_first_cluster; ++i) {
        uint32_t expected = i+1 == layout.upcase_first_cluster ||
            i+1 == layout.root_first_cluster || i == layout.root_first_cluster
            ? UINT32_MAX : i+1;
        assert(fat_entry(i) == expected);
    }
    assert(fat_entry(layout.root_first_cluster+1) == 0);
    uint64_t bitmap = cluster_lba(2);
    for (uint32_t i = 0; i < layout.cluster_count; ++i)
        assert(((disk[bitmap+i/4096][(i%4096)/8] >> (i%8)) & 1u)
               == (unsigned)(i < layout.root_first_cluster-1));
    uint64_t upcase = cluster_lba(layout.upcase_first_cluster);
    assert(!memcmp(disk+upcase, ventoy_android_exfat_upcase_data(),
                   VENTOY_ANDROID_EXFAT_UPCASE_SIZE));
    uint64_t root = cluster_lba(layout.root_first_cluster);
    assert(disk[root][0] == 0x83 && disk[root][1] == 6);
    for (unsigned i = 0; i < 6; ++i) {
        assert(disk[root][2+i*2] == opt.label[i]);
        assert(!disk[root][3+i*2]);
    }
    assert(disk[root][32] == 0x81 && disk[root][64] == 0x82);
    assert(le32(disk[root]+68) == VENTOY_ANDROID_EXFAT_UPCASE_CHECKSUM);
    unsigned writes = f.writes, flushes = f.flushes;
    ventoy_android_block_io readonly = io;
    readonly.write = NULL; readonly.flush = NULL;
    assert(!ventoy_android_verify_exfat(&readonly, &plan, &opt));
    const uint64_t corrupt[] = {f.start, f.start+11, f.start+12,
        f.start+23, f.start+layout.fat_offset, bitmap, upcase, root};
    for (size_t i = 0; i < sizeof corrupt / sizeof corrupt[0]; ++i) {
        disk[corrupt[i]][0] ^= 1;
        assert(ventoy_android_verify_exfat(&readonly, &plan, &opt) == -EIO);
        disk[corrupt[i]][0] ^= 1;
    }
    assert(f.writes == writes && f.flushes == flushes);
    f.cancel_after = writes;
    assert(ventoy_android_verify_exfat(&readonly, &plan, &opt) == -ECANCELED);
}
static void failures(void) {
    setup(VENTOY_ANDROID_MBR);
    f.fail_write = 2;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) == -EIO);
    assert(f.writes == 2 && f.flushes == 1);
    setup(VENTOY_ANDROID_GPT);
    f.fail_flush = 1;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) == -EIO);
    assert(f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_MBR);
    f.corrupt = true;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) == -EIO);
    assert(f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_GPT);
    f.cancel_after = 1;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) == -ECANCELED);
    assert(f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_MBR);
    io.flush = NULL;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) == -ENOSYS);
    assert(!f.writes);
    io.flush = flush;
    disk[0][510] = 0;
    assert(ventoy_android_format_exfat(&io, &plan, &opt, true) != 0);
    assert(!f.writes);
}
int main(void) {
    geometry();
    valid_format(VENTOY_ANDROID_MBR);
    valid_format(VENTOY_ANDROID_GPT);
    failures();
    return 0;
}
