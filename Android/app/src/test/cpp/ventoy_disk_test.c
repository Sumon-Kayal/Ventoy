#include "../../main/cpp/ventoy_disk.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SECTORS 131072u
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Failed line %d: %s\n", __LINE__, #x); return EXIT_FAILURE; } } while (0)

static uint8_t primary[34][512], backup[33][512];

static int read_disk(void *ctx, uint64_t lba, uint32_t count, void *out) {
    (void)ctx;
    uint8_t *p = out;
    for (uint32_t i = 0; i < count; ++i, ++lba, p += 512) {
        if (lba < 34) memcpy(p, primary[lba], 512);
        else if (lba >= SECTORS - 33 && lba < SECTORS)
            memcpy(p, backup[lba - (SECTORS - 33)], 512);
        else return -EIO;
    }
    return 0;
}

static void put32(uint8_t *p, uint32_t v) {
    for (unsigned i = 0; i < 4; ++i) p[i] = (uint8_t)(v >> (8 * i));
}
static void put64(uint8_t *p, uint64_t v) {
    put32(p, (uint32_t)v);
    put32(p + 4, (uint32_t)(v >> 32));
}
static uint32_t crc(const void *data, size_t n) {
    const uint8_t *p = data;
    uint32_t v = UINT32_MAX;
    while (n--) {
        v ^= *p++;
        for (unsigned i = 0; i < 8; ++i)
            v = (v >> 1) ^ (0xedb88320u & (0u - (v & 1u)));
    }
    return ~v;
}
static void header_crc(uint8_t *h) {
    put32(h + 16, 0);
    put32(h + 16, crc(h, 92));
}
static void mbr(void) {
    memset(primary, 0, sizeof primary);
    memset(backup, 0, sizeof backup);
    primary[0][510] = 0x55;
    primary[0][511] = 0xaa;
    primary[0][450] = 7;
    primary[0][466] = 0xef;
    put32(primary[0] + 454, 2048);
    put32(primary[0] + 458, 4096);
    put32(primary[0] + 470, 6144);
    put32(primary[0] + 474, 65536);
}
static void sync_tables(void) {
    memcpy(backup, primary + 2, 16384);
    uint32_t sum = crc(primary + 2, 16384);
    put32(primary[1] + 88, sum);
    put32(backup[32] + 88, sum);
    header_crc(primary[1]);
    header_crc(backup[32]);
}
static void gpt(void) {
    mbr();
    memset(primary[0] + 446, 0, 64);
    primary[0][450] = 0xee;
    put32(primary[0] + 454, 1);
    put32(primary[0] + 458, SECTORS - 1);
    uint8_t *h = primary[1], *e = primary[2];
    memcpy(h, "EFI PART", 8);
    put32(h + 8, 0x10000);
    put32(h + 12, 92);
    put64(h + 24, 1);
    put64(h + 32, SECTORS - 1);
    put64(h + 40, 34);
    put64(h + 48, SECTORS - 34);
    h[56] = 1;
    put64(h + 72, 2);
    put32(h + 80, 128);
    put32(h + 84, 128);
    e[0] = 1;
    e[16] = 2;
    e[128] = 2;
    e[144] = 3;
    put64(e + 32, 2048);
    put64(e + 40, 6143);
    put64(e + 160, 6144);
    put64(e + 168, 71679);
    const char name[] = "VTOYEFI";
    for (unsigned i = 0; i < sizeof name; ++i)
        e[184 + i * 2] = (uint8_t)name[i];
    memcpy(backup[32], h, 512);
    put64(backup[32] + 24, SECTORS - 1);
    put64(backup[32] + 32, 1);
    put64(backup[32] + 72, SECTORS - 33);
    sync_tables();
}

int main(void) {
    ventoy_android_block_io io = {
        .sector_count = SECTORS, .sector_size = 512, .read = read_disk
    };
    ventoy_android_disk_layout layout;
    mbr();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == 0);
    CHECK(layout.style == VENTOY_ANDROID_MBR && layout.efi_start == 6144);
    CHECK(layout.reserved_tail_sectors == SECTORS - 71680);
    primary[0][510] = 0;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -ENOENT);
    CHECK(layout.efi_start == 0);
    mbr();
    put32(primary[0] + 470, 6143);
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == 0);
    CHECK(layout.style == VENTOY_ANDROID_GPT && layout.efi_sectors == 65536);
    CHECK(layout.reserved_tail_sectors == SECTORS - 33 - 71680);
    primary[1][16] ^= 1;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    primary[2][0] ^= 1;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    backup[32][16] ^= 1;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    backup[0][0] ^= 1;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    backup[32][56] ^= 1;
    header_crc(backup[32]);
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    put64(primary[2] + 168, SECTORS);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    primary[2][184] = 'X';
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -ENOENT);
    gpt();
    put32(primary[1] + 8, 0x20000);
    put32(backup[32] + 8, 0x20000);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    put32(primary[1] + 20, 1);
    put32(backup[32] + 20, 1);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    memset(primary[1] + 56, 0, 16);
    memset(backup[32] + 56, 0, 16);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    memset(primary[2] + 144, 0, 16);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    memcpy(primary[2] + 144, primary[2] + 16, 16);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    put32(primary[0] + 458, 1234);
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    primary[0][466] = 7; /* hybrid protective MBR */
    put32(primary[0] + 470, 2048);
    put32(primary[0] + 474, 4096);
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    gpt();
    uint8_t *third = primary[2] + 256;
    third[0] = 1; third[16] = 4;
    put64(third + 32, 80000);
    put64(third + 40, 81000);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == 0);
    /* The disk can have room for an entry beyond the declared last usable LBA. */
    put64(primary[1] + 48, 80500);
    put64(backup[32] + 48, 80500);
    sync_tables();
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    mbr();
    primary[0][446] = 0x7f;
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    mbr();
    put32(primary[0] + 486, 90000); /* nonempty geometry with a zero type */
    put32(primary[0] + 490, 10);
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    mbr();
    primary[0][450] = 0x0f; /* extended container must not be mistaken for data */
    CHECK(ventoy_android_inspect_layout(&io, &layout) == -EINVAL);
    puts("Native disk inspection regression tests passed");
    return EXIT_SUCCESS;
}
