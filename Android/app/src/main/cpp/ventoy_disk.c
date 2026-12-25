/* SPDX-License-Identifier: GPL-3.0-or-later
 * Android adaptation of LinuxGUI/Ventoy2Disk/Core/ventoy_disk.c.
 * Copyright (c) 2021, longpanda <admin@ventoy.net>
 */
#include "ventoy_disk.h"
#include <errno.h>
#include <string.h>

static uint32_t le32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static uint64_t le64(const uint8_t *p) {
    return le32(p) | ((uint64_t)le32(p + 4) << 32);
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

int ventoy_android_inspect_layout(const ventoy_android_block_io *io,
                                  ventoy_android_disk_layout *layout) {
    uint8_t mbr[512], header[512], entries[16384];
    ventoy_android_disk_layout candidate = {0};
    uint64_t limit;
    int rc;
    if (!layout) return -EINVAL;
    memset(layout, 0, sizeof *layout);
    if (!io || io->sector_size != 512 || !io->sector_count) return -EINVAL;
    limit = io->sector_count;
    rc = ventoy_android_read(io, 0, 1, mbr);
    if (rc) return rc;
    if (mbr[510] != 0x55 || mbr[511] != 0xaa) return -ENOENT;
    if (mbr[450] == 0xee) {
        if (limit < 68) return -EINVAL;
        rc = ventoy_android_read(io, 1, 1, header);
        if (rc) return rc;
        if (memcmp(header, "EFI PART", 8)) return -EINVAL;
        uint32_t size = le32(header + 12);
        uint32_t checksum = le32(header + 16);
        if (size < 92 || size > 512) return -EINVAL;
        memset(header + 16, 0, 4);
        if (crc32(header, size) != checksum) return -EINVAL;
        if (le64(header + 24) != 1 || le64(header + 32) != limit - 1 ||
            le64(header + 72) != 2 || le32(header + 80) != 128 ||
            le32(header + 84) != 128) return -EINVAL;
        uint64_t first = le64(header + 40), last = le64(header + 48);
        if (first < 34 || last < first || last > limit - 34) return -EINVAL;
        rc = ventoy_android_read(io, 2, 32, entries);
        if (rc) return rc;
        if (crc32(entries, sizeof entries) != le32(header + 88)) return -EINVAL;
        /* Require a consistent backup GPT before trusting the layout. */
        uint8_t backup[512], backup_sector[512];
        rc = ventoy_android_read(io, limit - 1, 1, backup);
        if (rc) return rc;
        if (memcmp(backup, "EFI PART", 8)) return -EINVAL;
        uint32_t backup_size = le32(backup + 12);
        uint32_t backup_crc = le32(backup + 16);
        if (backup_size != size || backup_size < 92 || backup_size > 512)
            return -EINVAL;
        memset(backup + 16, 0, 4);
        if (crc32(backup, backup_size) != backup_crc ||
            le32(backup + 8) != le32(header + 8) ||
            le64(backup + 24) != limit - 1 ||
            le64(backup + 32) != 1 ||
            le64(backup + 40) != first ||
            le64(backup + 48) != last ||
            memcmp(backup + 56, header + 56, 16) ||
            le64(backup + 72) != limit - 33 ||
            le32(backup + 80) != 128 ||
            le32(backup + 84) != 128 ||
            le32(backup + 88) != le32(header + 88))
            return -EINVAL;
        for (uint32_t i = 0; i < 32; ++i) {
            rc = ventoy_android_read(io, limit - 33 + i, 1, backup_sector);
            if (rc) return rc;
            if (memcmp(backup_sector, entries + i * 512, 512))
                return -EINVAL;
        }
        static const uint8_t name[] = {'V',0,'T',0,'O',0,'Y',0,'E',0,'F',0,'I',0,0,0};
        static const uint8_t zero_guid[16] = {0};
        if (!memcmp(entries, zero_guid, 16) ||
            !memcmp(entries + 128, zero_guid, 16) ||
            memcmp(entries + 128 + 56, name, sizeof name)) return -ENOENT;
        uint64_t a = le64(entries + 32), b = le64(entries + 40);
        uint64_t c = le64(entries + 160), d = le64(entries + 168);
        if (a < first || b < a || c < first || d < c || b > last || d > last)
            return -EINVAL;
        candidate.style = VENTOY_ANDROID_GPT;
        candidate.data_start = a;
        candidate.data_sectors = b - a + 1;
        candidate.efi_start = c;
        candidate.efi_sectors = d - c + 1;
        limit -= 33;
    } else {
        candidate.style = VENTOY_ANDROID_MBR;
        if (!mbr[450] || !mbr[466]) return -ENOENT;
        candidate.data_start = le32(mbr + 454);
        candidate.data_sectors = le32(mbr + 458);
        candidate.efi_start = le32(mbr + 470);
        candidate.efi_sectors = le32(mbr + 474);
    }
    if (candidate.data_start < 2048 || !candidate.data_sectors ||
        candidate.efi_sectors != 65536) return -ENOENT;
    if (candidate.data_start >= limit ||
        candidate.data_sectors > limit - candidate.data_start ||
        candidate.efi_start != candidate.data_start + candidate.data_sectors ||
        candidate.efi_start >= limit ||
        candidate.efi_sectors > limit - candidate.efi_start) return -EINVAL;
    candidate.reserved_tail_sectors =
        limit - candidate.efi_start - candidate.efi_sectors;
    uint64_t tail=candidate.efi_start+candidate.efi_sectors;
    uint64_t starts[126],ends[126];
    unsigned used=0;
    unsigned count=candidate.style==VENTOY_ANDROID_GPT?128:4;
    for(unsigned i=2;i<count;++i) {
        uint64_t start,end;
        if(candidate.style==VENTOY_ANDROID_GPT) {
            const uint8_t *p=entries+i*128;
            static const uint8_t zero[16]={0};
            if(!memcmp(p,zero,16)) continue;
            start=le64(p+32); end=le64(p+40);
            if(end<start || end>=limit) return -EINVAL;
            ++end;
        } else {
            const uint8_t *p=mbr+446+i*16;
            if(!p[4]) continue;
            if(p[4]==0x05 || p[4]==0x0f || p[4]==0x85 || p[4]==0xee) return -EINVAL;
            start=le32(p+8); end=start+le32(p+12);
        }
        if(start<tail || end<=start || end>limit) return -EINVAL;
        for(unsigned j=0;j<used;++j)
            if(start<ends[j] && starts[j]<end) return -EINVAL;
        starts[used]=start; ends[used++]=end;
    }
    *layout = candidate;
    return 0;
}
