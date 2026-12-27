/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_fat_session.h"
#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Failed line %d: %s\n", __LINE__, #x); return EXIT_FAILURE; } } while (0)
#define START 6144u
#define VOLUME 65536u
#define ROOT 129u
#define DATA 161u

static const char payload[] = "VENTOY_VERSION=1.2.3\n";
struct fixture { int corrupt; int error; int cancelled; int cycle; int file_cycle; int fail_root; };
static int cancelled(void *context) { return ((struct fixture *)context)->cancelled; }

static void put16(uint8_t *p, uint16_t n) {
    p[0] = (uint8_t)n; p[1] = (uint8_t)(n >> 8);
}
static void put32(uint8_t *p, uint32_t n) {
    put16(p, (uint16_t)n); put16(p + 2, (uint16_t)(n >> 16));
}
static int read_disk(void *context, uint64_t lba, uint32_t count, void *buffer) {
    struct fixture *f = context;
    if (f->error) return f->error;
    if (f->fail_root && lba == START + ROOT) { f->fail_root = 0; return -EIO; }
    if (lba < START || lba >= START + VOLUME ||
        count > START + VOLUME - lba) return -ERANGE;
    uint8_t *p = buffer;
    for (uint32_t i = 0; i < count; ++i, p += 512) {
        uint64_t s = lba - START + i;
        memset(p, 0, 512);
        if (s == 0 && !f->corrupt) {
            p[0] = 0xeb; p[1] = 0x3c; p[2] = 0x90;
            memcpy(p + 3, "MSDOS5.0", 8);
            put16(p + 11, 512);
            p[13] = 4;
            put16(p + 14, 1);
            p[16] = 2;
            put16(p + 17, 512);
            p[21] = 0xf8;
            put16(p + 22, 64);
            put16(p + 24, 63);
            put16(p + 26, 255);
            put32(p + 28, START);
            put32(p + 32, VOLUME);
            p[36] = 0x80; p[38] = 0x29;
            put32(p + 39, 1234);
            memcpy(p + 43, "VTOYEFI    ", 11);
            memcpy(p + 54, "FAT16   ", 8);
            p[510] = 0x55; p[511] = 0xaa;
        } else if (s == 1 || s == 65) {
            put16(p, 0xfff8); put16(p + 2, 0xffff);
            put16(p + 4, (f->cycle || f->file_cycle) ? 2 : 0xffff);
        } else if (s == ROOT) {
            if (f->cycle) {
                memcpy(p, "LOOP       ", 11);
                p[11] = 0x10;
                put16(p + 26, 2);
                continue;
            }
            memcpy(p, "GRUB    CFG", 11);
            p[11] = 0x20;
            put16(p + 26, 2);
            put32(p + 28, f->file_cycle ? 4096 : sizeof payload - 1);
            memcpy(p + 32, "EMPTY   TXT", 11);
            p[43] = 0x20;
        } else if (f->cycle && s >= DATA && s < DATA + 4) {
            memset(p, 0xe5, 512);
        } else if (s == DATA) {
            memcpy(p, payload, sizeof payload - 1);
        }
    }
    return 0;
}

struct thread_check {
    ventoy_android_fat_session *session;
    int result;
};
static void *foreign_thread(void *arg) {
    struct thread_check *t = arg;
    t->result = ventoy_android_fat_session_exists(t->session, "/GRUB.CFG");
    ventoy_android_fat_session_close(t->session);
    return NULL;
}

int main(void) {
    struct fixture f = {0};
    ventoy_android_block_io io = {
        .context = &f, .sector_count = 131072, .sector_size = 512,
        .read = read_disk, .cancelled = cancelled
    };
    ventoy_android_disk_layout layout = {
        .style = VENTOY_ANDROID_MBR, .data_start = 2048,
        .data_sectors = 4096, .efi_start = START, .efi_sectors = VOLUME
    };
    ventoy_android_fat_session *s = NULL, *other = NULL;
    uint8_t buffer[512];
    size_t n = 0;
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) == 0 && s);
    CHECK(ventoy_android_fat_session_open(&io, &layout, &other) == -EBUSY);
    CHECK(other == NULL);
    f.fail_root = 1;
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == -EIO);
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == 1);
    f.cancelled = 1;
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == -ECANCELED);
    CHECK(ventoy_android_fat_session_read(s, "/GRUB.CFG", buffer, sizeof buffer, &n) == -ECANCELED);
    f.cancelled = 0;
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == 1);
    CHECK(ventoy_android_fat_session_exists(s, "/MISSING.TXT") == 0);
    CHECK(ventoy_android_fat_session_read(s, "/GRUB.CFG", buffer, sizeof buffer, &n) == 0);
    CHECK(n == sizeof payload - 1 && !memcmp(buffer, payload, n));
    CHECK(ventoy_android_fat_session_read(s, "/GRUB.CFG", buffer, 5, &n) == 0);
    CHECK(n == 5 && !memcmp(buffer, payload, n));
    CHECK(ventoy_android_fat_session_read(s, "/EMPTY.TXT", buffer, sizeof buffer, &n) == 0);
    CHECK(n == 0);
    CHECK(ventoy_android_fat_session_read(s, "/MISSING.TXT", buffer, sizeof buffer, &n) == -ENOENT);
    CHECK(n == 0);
    CHECK(ventoy_android_fat_session_read(s, "GRUB.CFG", buffer, sizeof buffer, &n) == -EINVAL);
    struct thread_check t = { .session = s };
    pthread_t thread;
    CHECK(pthread_create(&thread, NULL, foreign_thread, &t) == 0);
    CHECK(pthread_join(thread, NULL) == 0);
    CHECK(t.result == -EPERM);
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == 1);
    ventoy_android_fat_session_close(s);
    s = NULL;
    CHECK(ventoy_android_fat_media_read(0, buffer, 1) == 0);
    f.corrupt = 1;
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) < 0 && !s);
    f.corrupt = 0;
    f.error = -EIO;
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) == -EIO && !s);
    f.error = 0;
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) == 0 && s);
    CHECK(ventoy_android_fat_session_exists(s, "/GRUB.CFG") == 1);
    ventoy_android_fat_session_close(s);
    f.cycle = 1;
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) == 0 && s);
    CHECK(ventoy_android_fat_session_exists(s, "/LOOP/MISSING.TXT") == -EIO);
    CHECK(ventoy_android_fat_session_read(s, "/LOOP/MISSING.TXT", buffer, sizeof buffer, &n) == -EIO);
    ventoy_android_fat_session_close(s);
    f.cycle = 0;
    f.file_cycle = 1;
    uint8_t large[4096];
    CHECK(ventoy_android_fat_session_open(&io, &layout, &s) == 0 && s);
    CHECK(ventoy_android_fat_session_read(s, "/GRUB.CFG", large, sizeof large, &n) == -EIO);
    ventoy_android_fat_session_close(s);
    ventoy_android_fat_session_close(NULL);
    puts("Native FAT session regression tests passed");
    return EXIT_SUCCESS;
}
