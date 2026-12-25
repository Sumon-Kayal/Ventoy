/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_bootloader.h"
#include <assert.h>
#include <errno.h>
#include <string.h>

#define SECTORS UINT64_C(131072)
typedef struct {
    uint8_t head[2048][512], tail[33][512];
    uint64_t order[16];
    unsigned writes, flushes, fail_write, fail_flush, cancel_after;
    bool corrupt;
} fixture;
static fixture f;
static uint8_t *sector(uint64_t lba) {
    if (lba < 2048) return f.head[lba];
    if (lba >= SECTORS - 33 && lba < SECTORS)
        return f.tail[lba - (SECTORS - 33)];
    return NULL;
}
static int read_disk(void *ctx, uint64_t lba, uint32_t count, void *buffer) {
    fixture *d = ctx;
    for (uint32_t i = 0; i < count; ++i) {
        uint8_t *p = sector(lba + i);
        if (!p) return -ERANGE;
        memcpy((uint8_t *)buffer + (size_t)i * 512, p, 512);
    }
    if (d->corrupt && d->writes)
        ((uint8_t *)buffer)[0] ^= 1;
    return 0;
}
static int write_disk(void *ctx, uint64_t lba, uint32_t count, const void *buffer) {
    fixture *d = ctx;
    assert(d->writes < sizeof d->order / sizeof d->order[0]);
    d->order[d->writes++] = lba;
    if (d->writes == d->fail_write) return -EIO;
    for (uint32_t i = 0; i < count; ++i) {
        uint8_t *p = sector(lba + i);
        if (!p) return -ERANGE;
        memcpy(p, (const uint8_t *)buffer + (size_t)i * 512, 512);
    }
    return 0;
}
static int flush_disk(void *ctx) {
    fixture *d = ctx;
    return ++d->flushes == d->fail_flush ? -EIO : 0;
}
static int cancelled(void *ctx) {
    fixture *d = ctx;
    return d->cancel_after && d->writes >= d->cancel_after;
}
static ventoy_android_block_io io = {
    .context = &f, .sector_count = SECTORS, .sector_size = 512,
    .read = read_disk, .write = write_disk, .flush = flush_disk,
    .cancelled = cancelled
};
static uint8_t mbr[512], core[33 * 512];
static ventoy_android_boot_assets assets;
static ventoy_android_partition_plan plan;
static void setup(ventoy_android_partition_style style) {
    memset(&f, 0, sizeof f);
    ventoy_android_partition_options options = {
        .style = style, .reserved_tail_sectors = 2048, .efi_system_type = true
    };
    const uint8_t disk[16] = {1}, data[16] = {2}, efi[16] = {3};
    assert(ventoy_android_plan_partitions(&io, &options, &plan) == 0);
    assert(ventoy_android_write_partitions(&io, &plan, disk, data, efi, true) == 0);
    f.writes = f.flushes = 0;
    memset(mbr, 0x6a, sizeof mbr);
    mbr[510] = 0x55; mbr[511] = 0xaa;
    memset(core, 0x3c, sizeof core);
    assets = (ventoy_android_boot_assets){
        .mbr_template = mbr, .mbr_template_size = sizeof mbr,
        .core_image = core, .core_image_size = sizeof core,
        .core_start_sector = style == VENTOY_ANDROID_GPT ? 34 : 1
    };
    memset(f.head[0] + 440, 0x91, 6);
    memset(f.head[2040], 0x77, 512);
}
static int install(bool authorized) {
    return ventoy_android_install_bootloader(&io, &plan, &assets, authorized);
}
static void valid_install(ventoy_android_partition_style style) {
    setup(style);
    uint8_t preserved[72], protected_sector[512], gpt[33][512];
    memcpy(preserved, f.head[0] + 440, sizeof preserved);
    memcpy(protected_sector, f.head[2040], sizeof protected_sector);
    memcpy(gpt, f.head + 1, sizeof gpt);
    assert(ventoy_android_validate_boot_assets(&io, &plan, &assets) == 0);
    assert(install(false) == -EPERM && !f.writes);
    assert(install(true) == 0);
    assert(f.writes == 3 && f.flushes == 3);
    assert(f.order[0] == assets.core_start_sector);
    assert(f.order[1] == assets.core_start_sector + 32);
    assert(f.order[2] == 0);
    assert(!memcmp(f.head[0], mbr, 440));
    assert(!memcmp(f.head[0] + 440, preserved, sizeof preserved));
    assert(!memcmp(f.head + assets.core_start_sector, core, sizeof core));
    assert(!memcmp(f.head[2040], protected_sector, sizeof protected_sector));
    if (style == VENTOY_ANDROID_GPT)
        assert(!memcmp(f.head + 1, gpt, sizeof gpt));
    ventoy_android_disk_layout layout;
    assert(ventoy_android_inspect_layout(&io, &layout) == 0);
    assert(layout.style == style && layout.efi_start == plan.layout.efi_start);
}
static void invalid_assets(void) {
    setup(VENTOY_ANDROID_GPT);
    ventoy_android_boot_assets saved = assets;
    assets.mbr_template_size = 511;
    assert(install(true) == -EINVAL);
    assets = saved;
    mbr[510] = 0;
    assert(install(true) == -EINVAL);
    mbr[510] = 0x55;
    assets.core_image_size = 513;
    assert(install(true) == -EINVAL);
    assets.core_image_size = 0;
    assert(install(true) == -EINVAL);
    assets = saved;
    assets.core_image = NULL;
    assert(install(true) == -EINVAL);
    assets = saved;
    for (unsigned i = 0; i < 34; ++i) {
        assets.core_start_sector = i;
        assert(install(true) == -ERANGE);
    }
    assets.core_start_sector = 2040 - 32;
    assert(install(true) == -ERANGE);
    assets.core_start_sector = UINT64_MAX;
    assert(install(true) == -ERANGE);
    assets.core_start_sector = 2040 - 33;
    assert(ventoy_android_validate_boot_assets(&io, &plan, &assets) == 0);
    assert(!f.writes);
    setup(VENTOY_ANDROID_MBR);
    assets.core_start_sector = 0;
    assert(install(true) == -ERANGE && !f.writes);
}
static void mismatched_layout(void) {
    setup(VENTOY_ANDROID_MBR);
    ventoy_android_partition_options options = {
        .style = VENTOY_ANDROID_MBR, .reserved_tail_sectors = 4096,
        .efi_system_type = true
    };
    assert(ventoy_android_plan_partitions(&io, &options, &plan) == 0);
    assert(install(true) == -EINVAL && !f.writes);
    setup(VENTOY_ANDROID_GPT);
    f.tail[32][16] ^= 1;
    assert(install(true) != 0 && !f.writes);
}
static void failures(void) {
    setup(VENTOY_ANDROID_MBR);
    uint8_t old[512];
    memcpy(old, f.head[0], sizeof old);
    f.fail_write = 2;
    assert(install(true) == -EIO && f.writes == 2 && f.flushes == 1);
    assert(!memcmp(old, f.head[0], sizeof old));
    setup(VENTOY_ANDROID_GPT);
    f.fail_flush = 1;
    assert(install(true) == -EIO && f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_GPT);
    f.corrupt = true;
    assert(install(true) == -EIO && f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_GPT);
    f.cancel_after = 1;
    assert(install(true) == -ECANCELED && f.writes == 1 && f.flushes == 1);
    setup(VENTOY_ANDROID_MBR);
    f.fail_write = 3;
    assert(install(true) == -EIO && f.writes == 3 && f.flushes == 2);
    setup(VENTOY_ANDROID_MBR);
    io.flush = NULL;
    assert(install(true) == -ENOSYS && !f.writes);
    io.flush = flush_disk;
}
int main(void) {
    valid_install(VENTOY_ANDROID_MBR);
    valid_install(VENTOY_ANDROID_GPT);
    invalid_assets();
    mismatched_layout();
    failures();
    return 0;
}
