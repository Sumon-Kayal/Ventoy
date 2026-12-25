/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_fat_adapter.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Failed line %d: %s\n", __LINE__, #x); return EXIT_FAILURE; } } while (0)

struct fake_disk {
    uint64_t lba;
    uint32_t count;
    unsigned calls;
    int error;
    int cancelled;
};

static int read_disk(void *context, uint64_t lba, uint32_t count, void *buffer) {
    struct fake_disk *disk = context;
    disk->lba = lba;
    disk->count = count;
    ++disk->calls;
    if (disk->error) return disk->error;
    memset(buffer, 0xa5, (size_t)count * 512);
    return 0;
}
static int cancelled(void *context) {
    return ((struct fake_disk *)context)->cancelled;
}

int main(void) {
    struct fake_disk disk = {0};
    ventoy_android_block_io io = {
        .context = &disk, .sector_count = 131072, .sector_size = 512,
        .read = read_disk, .cancelled = cancelled
    };
    ventoy_android_disk_layout layout = {
        .style = VENTOY_ANDROID_GPT, .data_start = 2048,
        .data_sectors = 4096, .efi_start = 6144, .efi_sectors = 65536
    };
    ventoy_android_fat_adapter a, b;
    uint8_t buffer[1024] = {0};
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == 0);
    CHECK(ventoy_android_fat_read(&a, 3, 2, buffer) == 0);
    CHECK(disk.lba == 6147 && disk.count == 2);
    CHECK(buffer[0] == 0xa5 && buffer[1023] == 0xa5);
    CHECK(ventoy_android_fat_read(&a, 65535, 1, buffer) == 0);
    CHECK(disk.lba == 71679);
    unsigned calls = disk.calls;
    CHECK(ventoy_android_fat_read(&a, 65535, 2, buffer) == -ERANGE);
    CHECK(ventoy_android_fat_read(&a, 65536, 1, buffer) == -ERANGE);
    CHECK(ventoy_android_fat_read(&a, UINT64_MAX, 1, buffer) == -ERANGE);
    CHECK(ventoy_android_fat_read(&a, 0, UINT32_MAX, buffer) == -ERANGE);
    CHECK(ventoy_android_fat_read(&a, 0, 0, buffer) == -EINVAL);
    CHECK(ventoy_android_fat_read(&a, 0, 1, NULL) == -EINVAL);
    CHECK(disk.calls == calls);
    disk.error = -EIO;
    CHECK(ventoy_android_fat_read(&a, 0, 1, buffer) == -EIO);
    disk.error = 0;
    disk.cancelled = 1;
    calls = disk.calls;
    CHECK(ventoy_android_fat_read(&a, 0, 1, buffer) == -ECANCELED);
    CHECK(disk.calls == calls);
    disk.cancelled = 0;
    CHECK(ventoy_android_fat_media_read(0, buffer, 1) == 0);
    CHECK(ventoy_android_fat_init(&b, &io, &layout) == 0);
    CHECK(ventoy_android_fat_bind(&a) == 0);
    CHECK(ventoy_android_fat_bind(&b) == -EBUSY);
    CHECK(ventoy_android_fat_media_read(5, buffer, 1) == 1);
    CHECK(disk.lba == 6149);
    CHECK(ventoy_android_fat_media_read(65536, buffer, 1) == 0);
    disk.error = -EIO;
    CHECK(ventoy_android_fat_media_read(0, buffer, 1) == 0);
    disk.error = 0;
    ventoy_android_fat_unbind();
    calls = disk.calls;
    CHECK(ventoy_android_fat_media_read(0, buffer, 1) == 0);
    CHECK(disk.calls == calls);
    CHECK(ventoy_android_fat_bind(&b) == 0);
    ventoy_android_fat_unbind();
    ventoy_android_fat_unbind();
    io.sector_size = 4096;
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == -EINVAL);
    CHECK(a.io == NULL && a.sector_count == 0);
    io.sector_size = 512;
    layout.efi_start = UINT64_MAX;
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == -EINVAL);
    layout.efi_start = 6144;
    io.sector_count = 71679;
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == -EINVAL);
    io.sector_count = 131072;
    layout.efi_sectors = 0;
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == -EINVAL);
    layout.efi_sectors = 65536;
    io.read = NULL;
    CHECK(ventoy_android_fat_init(&a, &io, &layout) == -EINVAL);
    CHECK(ventoy_android_fat_bind(&a) == -EINVAL);
    puts("Native FAT adapter regression tests passed");
    return EXIT_SUCCESS;
}
