/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_partition.h"
#include <errno.h>
#include <string.h>

static void put32(uint8_t *p, uint32_t v) {
    for (unsigned i = 0; i < 4; ++i) p[i] = (uint8_t)(v >> (8 * i));
}
static void put64(uint8_t *p, uint64_t v) {
    put32(p, (uint32_t)v);
    put32(p + 4, (uint32_t)(v >> 32));
}
static uint32_t crc32(const uint8_t *p, size_t n) {
    uint32_t crc = UINT32_MAX;
    while (n--) {
        crc ^= *p++;
        for (unsigned i = 0; i < 8; ++i)
            crc = (crc >> 1) ^ (0xedb88320u & (0u - (crc & 1u)));
    }
    return ~crc;
}

int ventoy_android_plan_partitions(const ventoy_android_block_io *io,
    const ventoy_android_partition_options *options,
    ventoy_android_partition_plan *plan) {
    if (!plan) return -EINVAL;
    memset(plan, 0, sizeof *plan);
    if (!io || !options || io->sector_size != 512 ||
        !io->sector_count || io->sector_count > INT64_MAX / 512)
        return -EINVAL;
    uint64_t n = io->sector_count;
    if (options->style != VENTOY_ANDROID_MBR &&
        options->style != VENTOY_ANDROID_GPT) return -EINVAL;
    if (options->style == VENTOY_ANDROID_MBR && n > UINT64_C(0x100000000))
        return -ERANGE;
    uint64_t tail = options->style == VENTOY_ANDROID_GPT ? 33 : 0;
    if (n <= tail || options->reserved_tail_sectors > n - tail)
        return -ENOSPC;
    uint64_t available = n - tail - options->reserved_tail_sectors;
    if (available < 65536 + 2048 + 8192) return -ENOSPC;
    uint64_t efi = (available - 65536) & ~UINT64_C(7);
    if (efi < 2048 + 8192) return -ENOSPC;
    plan->disk_sectors = n;
    plan->efi_system_type = options->efi_system_type;
    plan->layout = (ventoy_android_disk_layout){
        .style = options->style, .data_start = 2048,
        .data_sectors = efi - 2048, .efi_start = efi,
        .efi_sectors = 65536,
        .reserved_tail_sectors = n - tail - efi - 65536
    };
    return 0;
}

int ventoy_android_validate_existing_partition_plan(const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan) {
    if (!io || !plan || plan->disk_sectors != io->sector_count) return -EINVAL;
    ventoy_android_partition_options options = {
        .style = plan->layout.style,
        .reserved_tail_sectors = plan->layout.reserved_tail_sectors,
        .efi_system_type = plan->efi_system_type
    };
    ventoy_android_partition_plan expected;
    int rc = ventoy_android_plan_partitions(io, &options, &expected);
    if (rc) return rc;
    const ventoy_android_disk_layout *a = &plan->layout, *b = &expected.layout;
    return a->data_start >= b->data_start && a->data_start < b->efi_start &&
        a->data_sectors == b->efi_start - a->data_start &&
        a->efi_start == b->efi_start && a->efi_sectors == b->efi_sectors &&
        a->reserved_tail_sectors == b->reserved_tail_sectors ? 0 : -EINVAL;
}

int ventoy_android_validate_partition_plan(const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan) {
    if (!plan || plan->layout.data_start != 2048) return -EINVAL;
    return ventoy_android_validate_existing_partition_plan(io, plan);
}

static void mbr_entry(uint8_t *p, uint8_t active, uint8_t type,
                      uint32_t start, uint32_t count) {
    p[0] = active;
    p[1] = 0xfe; p[2] = 0xff; p[3] = 0xff;
    p[4] = type;
    p[5] = 0xfe; p[6] = 0xff; p[7] = 0xff;
    put32(p + 8, start);
    put32(p + 12, count);
}

static const uint8_t basic_type[16] = {
    0xa2,0xa0,0xd0,0xeb,0xe5,0xb9,0x33,0x44,0x87,0xc0,0x68,0xb6,0xb7,0x26,0x99,0xc7
};
static const uint8_t esp_type[16] = {
    0x28,0x73,0x2a,0xc1,0x1f,0xf8,0xd2,0x11,0xba,0x4b,0x00,0xa0,0xc9,0x3e,0xc9,0x3b
};

static void gpt_entry(uint8_t *p, const uint8_t *type, const uint8_t *guid,
                      uint64_t start, uint64_t count, const char *name) {
    memcpy(p, type, 16);
    memcpy(p + 16, guid, 16);
    put64(p + 32, start);
    put64(p + 40, start + count - 1);
    for (unsigned i = 0; name[i] && i < 36; ++i)
        p[56 + 2 * i] = (uint8_t)name[i];
}

static void gpt_header(uint8_t *p, uint64_t n, bool backup,
                       const uint8_t *guid, uint32_t entries_crc) {
    memcpy(p, "EFI PART", 8);
    put32(p + 8, 0x00010000);
    put32(p + 12, 92);
    put64(p + 24, backup ? n - 1 : 1);
    put64(p + 32, backup ? 1 : n - 1);
    put64(p + 40, 34);
    put64(p + 48, n - 34);
    memcpy(p + 56, guid, 16);
    put64(p + 72, backup ? n - 33 : 2);
    put32(p + 80, 128);
    put32(p + 84, 128);
    put32(p + 88, entries_crc);
    put32(p + 16, crc32(p, 92));
}

static int write_checked(const ventoy_android_block_io *io, uint64_t lba,
                         uint32_t count, const uint8_t *data) {
    int rc = ventoy_android_write(io, lba, count, data);
    if (rc) return rc;
    rc = ventoy_android_flush(io);
    if (rc) return rc;
    uint8_t actual[512];
    for (uint32_t i = 0; i < count; ++i) {
        rc = ventoy_android_read(io, lba + i, 1, actual);
        if (rc) return rc;
        if (memcmp(actual, data + (size_t)i * 512, 512)) return -EIO;
    }
    return 0;
}

int ventoy_android_write_partitions(const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan, const uint8_t disk_guid[16],
    const uint8_t data_guid[16], const uint8_t efi_guid[16], bool explicitly_authorized) {
    if (!explicitly_authorized) return -EPERM;
    int rc = ventoy_android_validate_partition_plan(io, plan);
    if (rc) return rc;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    const ventoy_android_disk_layout *l = &plan->layout;
    if (l->data_start != 2048) return -EINVAL;
    uint64_t n = plan->disk_sectors;
    bool gpt = l->style == VENTOY_ANDROID_GPT;
    static const uint8_t zero[16] = {0};
    if (gpt && (!disk_guid || !data_guid || !efi_guid ||
        !memcmp(disk_guid, zero, 16) || !memcmp(data_guid, zero, 16) ||
        !memcmp(efi_guid, zero, 16) || !memcmp(disk_guid, data_guid, 16) ||
        !memcmp(disk_guid, efi_guid, 16) || !memcmp(data_guid, efi_guid, 16)))
        return -EINVAL;
    uint8_t mbr[512];
    rc = ventoy_android_read(io, 0, 1, mbr);
    if (rc) return rc;
    /* Fresh MBR installs use the caller-generated disk GUID as entropy. */
    if (!gpt) {
        if (!disk_guid) return -EINVAL;
        memcpy(mbr + 440, disk_guid, 4);
        if (!(mbr[440] | mbr[441] | mbr[442] | mbr[443])) mbr[440] = 1;
    }
    /* Preserve existing boot code. */
    memset(mbr + 446, 0, 64);
    mbr[510] = 0x55; mbr[511] = 0xaa;
    if (!gpt) {
        /* Explicitly authorized destructive reinstall: clear both GPT
         * metadata regions if either header or the protective MBR exists. */
        uint8_t probe[512], blank[512]={0};
        bool old_gpt=false;
        for(unsigned i=0;i<4;++i)
            if(mbr[446+i*16+4]==0xee) old_gpt=true;
        /* The original MBR entries were cleared above; reread them. */
        rc=ventoy_android_read(io,0,1,probe);
        if(rc) return rc;
        for(unsigned i=0;i<4;++i)
            if(probe[446+i*16+4]==0xee) old_gpt=true;
        rc=ventoy_android_read(io,1,1,probe);
        if(rc) return rc;
        if(!memcmp(probe,"EFI PART",8)) old_gpt=true;
        rc=ventoy_android_read(io,n-1,1,probe);
        if(rc) return rc;
        if(!memcmp(probe,"EFI PART",8)) old_gpt=true;
        if(old_gpt) {
            for(uint64_t i=n-33;i<n;++i) {
                rc=write_checked(io,i,1,blank);
                if(rc) return rc;
            }
            for(uint64_t i=1;i<34;++i) {
                rc=write_checked(io,i,1,blank);
                if(rc) return rc;
            }
        }
        mbr_entry(mbr + 446, 0x80, 0x07, (uint32_t)l->data_start,
                  (uint32_t)l->data_sectors);
        mbr_entry(mbr + 462, 0, plan->efi_system_type ? 0xef : 0x0e,
                  (uint32_t)l->efi_start, (uint32_t)l->efi_sectors);
        return write_checked(io, 0, 1, mbr);
    }
    uint8_t entries[16384] = {0}, primary[512] = {0}, backup[512] = {0};
    mbr_entry(mbr + 446, 0, 0xee, 1,
              n - 1 > UINT32_MAX ? UINT32_MAX : (uint32_t)(n - 1));
    mbr[447] = 0; mbr[448] = 2; mbr[449] = 0;
    gpt_entry(entries, basic_type, data_guid, l->data_start, l->data_sectors, "Ventoy");
    gpt_entry(entries + 128, plan->efi_system_type ? esp_type : basic_type,
              efi_guid, l->efi_start, l->efi_sectors, "VTOYEFI");
    put64(entries + 128 + 48, UINT64_C(0x8000000000000000));
    uint32_t checksum = crc32(entries, sizeof entries);
    gpt_header(primary, n, false, disk_guid, checksum);
    gpt_header(backup, n, true, disk_guid, checksum);
    /* Publish backup first, then primary, then protective MBR. */
    rc = write_checked(io, n - 33, 32, entries);
    if (!rc) rc = write_checked(io, n - 1, 1, backup);
    if (!rc) rc = write_checked(io, 2, 32, entries);
    if (!rc) rc = write_checked(io, 1, 1, primary);
    if (!rc) rc = write_checked(io, 0, 1, mbr);
    return rc;
}
