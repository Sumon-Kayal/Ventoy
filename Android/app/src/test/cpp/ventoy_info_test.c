/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_info.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Failed line %d: %s\n", __LINE__, #x); return EXIT_FAILURE; } } while (0)
#define START 6144u
#define VOLUME 65536u
#define ROOT 129u
#define DATA 161u
struct fixture {
    const char *config;
    int secure, boot, corrupt, bad_layout, cancelled;
};
static void put16(uint8_t *p, uint16_t n) {
    p[0] = (uint8_t)n; p[1] = (uint8_t)(n >> 8);
}
static void put32(uint8_t *p, uint32_t n) {
    put16(p, (uint16_t)n); put16(p + 2, (uint16_t)(n >> 16));
}
static void entry(uint8_t *p, const char *name, uint8_t attr,
                  uint16_t cluster, uint32_t size) {
    memcpy(p, name, 11); p[11] = attr;
    put16(p + 26, cluster); put32(p + 28, size);
}
static void long_entry(uint8_t *p, const char *name, const char *alias) {
    static const unsigned offsets[] = {1,3,5,7,9,14,16,18,20,22,24,28,30};
    uint8_t sum = 0;
    for (unsigned i = 0; i < 11; ++i)
        sum = (uint8_t)(((sum & 1) << 7) + (sum >> 1) + (uint8_t)alias[i]);
    p[0] = 0x41; p[11] = 0x0f; p[13] = sum;
    for (unsigned i = 0; i < 13; ++i) put16(p + offsets[i], (uint8_t)name[i]);
}
/* grubx64_real.efi is 16 characters, requiring two LFN entries. */
static void secure_entry(uint8_t *p) {
    const char *alias = "GRUBX6~1EFI";
    long_entry(p, "efi\0\377\377\377\377\377\377\377\377\377", alias);
    static const unsigned offsets[] = {1,3,5,7,9,14,16,18,20,22,24,28,30};
    for (unsigned i = 4; i < 13; ++i) put16(p + offsets[i], 0xffff);
    p[0] = 0x42;
    long_entry(p + 32, "grubx64_real.", alias);
    p[32] = 1;
    entry(p + 64, alias, 0x20, 6, 1);
}
static int read_disk(void *ctx, uint64_t lba, uint32_t count, void *buffer) {
    struct fixture *f = ctx;
    uint8_t *p = buffer;
    for (uint32_t i = 0; i < count; ++i, p += 512) {
        uint64_t absolute = lba + i;
        memset(p, 0, 512);
        if (absolute == 0) {
            p[450] = 7; put32(p + 454, 2048); put32(p + 458, 4096);
            p[466] = 0xef; put32(p + 470, START);
            put32(p + 474, f->bad_layout ? VOLUME - 1 : VOLUME);
            p[510] = 0x55; p[511] = 0xaa;
            continue;
        }
        if (absolute < START || absolute >= START + VOLUME) continue;
        uint64_t s = absolute - START;
        if (s == 0 && !f->corrupt) {
            p[0] = 0xeb; p[1] = 0x3c; p[2] = 0x90;
            memcpy(p + 3, "MSDOS5.0", 8);
            put16(p + 11, 512); p[13] = 4; put16(p + 14, 1);
            p[16] = 2; put16(p + 17, 512); p[21] = 0xf8;
            put16(p + 22, 64); put16(p + 24, 63); put16(p + 26, 255);
            put32(p + 28, START); put32(p + 32, VOLUME);
            p[36] = 0x80; p[38] = 0x29;
            memcpy(p + 43, "VTOYEFI    ", 11);
            memcpy(p + 54, "FAT16   ", 8);
            p[510] = 0x55; p[511] = 0xaa;
        } else if (s == 1 || s == 65) {
            put16(p, 0xfff8);
            for (unsigned c = 1; c <= 7; ++c) put16(p + 2*c, 0xffff);
        } else if (s == ROOT) {
            entry(p, "GRUB       ", 0x10, 2, 0);
            entry(p + 32, "EFI        ", 0x10, 4, 0);
        } else if (s == DATA) {
            entry(p, "GRUB    CFG", 0x20, 3, (uint32_t)strlen(f->config));
        } else if (s == DATA + 4) {
            memcpy(p, f->config, strlen(f->config));
        } else if (s == DATA + 8) {
            entry(p, "BOOT       ", 0x10, 5, 0);
        } else if (s == DATA + 12) {
            unsigned offset = 0;
            if (f->boot) { entry(p, "BOOTX64 EFI", 0x20, 7, 1); offset = 32; }
            if (f->secure) secure_entry(p + offset);
        }
    }
    return 0;
}
static int cancelled(void *ctx) { return ((struct fixture *)ctx)->cancelled; }
static int cleared(const ventoy_android_installation_info *info) {
    const unsigned char *p = (const unsigned char *)info;
    for (size_t i = 0; i < sizeof *info; ++i) if (p[i]) return 0;
    return 1;
}
int main(void) {
    struct fixture f = {.config = "set VENTOY_VERSION=\"1.2.3\"\n", .boot = 1, .secure = 1};
    ventoy_android_block_io io = {.context = &f, .sector_count = 131072,
        .sector_size = 512, .read = read_disk, .cancelled = cancelled};
    ventoy_android_installation_info info;
    CHECK(ventoy_android_inspect_installation(&io, &info) == 0);
    CHECK(!strcmp(info.version, "1.2.3"));
    CHECK(info.secure_boot == VENTOY_ANDROID_SECURE_BOOT_ENABLED);
    CHECK(info.layout.style == VENTOY_ANDROID_MBR && info.layout.data_start == 2048);
    CHECK(info.layout.data_sectors == 4096 && info.layout.efi_start == START);
    CHECK(info.layout.efi_sectors == VOLUME && info.layout.reserved_tail_sectors == 131072 - START - VOLUME);
    f.secure = 0;
    CHECK(ventoy_android_inspect_installation(&io, &info) == 0);
    CHECK(info.secure_boot == VENTOY_ANDROID_SECURE_BOOT_DISABLED);
    f.boot = 0;
    CHECK(ventoy_android_inspect_installation(&io, &info) == 0);
    CHECK(info.secure_boot == VENTOY_ANDROID_SECURE_BOOT_UNKNOWN);
    const char *bad[] = {"# VENTOY_VERSION=1.2.3\n", "VENTOY_VERSION=\n",
        "VENTOY_VERSION=\"1.2.3\n", "VENTOY_VERSION=bad\n",
        "VENTOY_VERSION=1.2.3;bad\n",
        "VENTOY_VERSION=1234567890123456789012345678901234567890123456789012345678901234\n"};
    for (size_t i = 0; i < sizeof bad / sizeof bad[0]; ++i) {
        f.config = bad[i];
        memset(&info, 0xff, sizeof info);
        CHECK(ventoy_android_inspect_installation(&io, &info) < 0 && cleared(&info));
    }
    f.config = "VENTOY_VERSION=1.2.3-beta\n";
    f.bad_layout = 1;
    CHECK(ventoy_android_inspect_installation(&io, &info) < 0 && cleared(&info));
    f.bad_layout = 0; f.corrupt = 1;
    CHECK(ventoy_android_inspect_installation(&io, &info) < 0 && cleared(&info));
    f.corrupt = 0; f.cancelled = 1;
    CHECK(ventoy_android_inspect_installation(&io, &info) == -ECANCELED && cleared(&info));
    f.cancelled = 0;
    CHECK(ventoy_android_inspect_installation(&io, &info) == 0);
    CHECK(!strcmp(info.version, "1.2.3-beta"));
    puts("Native Ventoy installation inspection regression tests passed");
    return EXIT_SUCCESS;
}
