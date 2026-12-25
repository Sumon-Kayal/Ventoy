/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_bootloader.h"
#include <errno.h>
#include <string.h>

int ventoy_android_validate_boot_assets(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets) {
    int rc = ventoy_android_validate_existing_partition_plan(io, plan);
    if (rc) return rc;
    if (!assets || !assets->mbr_template || !assets->core_image ||
        assets->mbr_template_size != 512 || !assets->core_image_size ||
        assets->core_image_size % 512) return -EINVAL;
    if (assets->mbr_template[510] != 0x55 ||
        assets->mbr_template[511] != 0xaa) return -EINVAL;
    uint64_t start = assets->core_start_sector;
    uint64_t count = assets->core_image_size / 512;
    uint64_t minimum = plan->layout.style == VENTOY_ANDROID_GPT ? 34 : 1;
    /* Conservatively protect the entire final eight sectors before data. */
    const uint64_t limit = VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE;
    if (start < minimum || start >= limit || count > limit - start ||
        start >= plan->layout.data_start ||
        count > plan->layout.data_start - start) return -ERANGE;
    return 0;
}

static bool same_layout(const ventoy_android_disk_layout *a,
                        const ventoy_android_disk_layout *b) {
    return a->style == b->style &&
        a->data_start == b->data_start &&
        a->data_sectors == b->data_sectors &&
        a->efi_start == b->efi_start &&
        a->efi_sectors == b->efi_sectors &&
        a->reserved_tail_sectors == b->reserved_tail_sectors;
}

static int write_verified(const ventoy_android_block_io *io, uint64_t start,
                          uint32_t count, const uint8_t *data) {
    int rc = ventoy_android_write(io, start, count, data);
    if (rc) return rc;
    rc = ventoy_android_flush(io);
    if (rc) return rc;
    uint8_t actual[512];
    for (uint32_t i = 0; i < count; ++i) {
        rc = ventoy_android_read(io, start + i, 1, actual);
        if (rc) return rc;
        if (memcmp(actual, data + (size_t)i * 512, sizeof actual))
            return -EIO;
    }
    return 0;
}

static int install_bootloader(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    const ventoy_android_boot_identity *identity,
    bool explicitly_authorized) {
    if (!explicitly_authorized) return -EPERM;
    int rc = identity ? ventoy_android_validate_boot_assets_with_identity(io, plan, assets, identity)
                      : ventoy_android_validate_boot_assets(io, plan, assets);
    if (rc) return rc;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    ventoy_android_disk_layout actual;
    rc = ventoy_android_inspect_layout(io, &actual);
    if (rc) return rc;
    if (!same_layout(&actual, &plan->layout)) return -EINVAL;

    uint8_t mbr[512], current[512];
    rc = ventoy_android_read(io, 0, 1, mbr);
    if (rc) return rc;
    if (mbr[510] != 0x55 || mbr[511] != 0xaa) return -EINVAL;
    uint8_t old_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
    memcpy(old_uuid, mbr + VENTOY_ANDROID_BOOT_UUID_OFFSET, sizeof old_uuid);
    memcpy(mbr, assets->mbr_template, VENTOY_ANDROID_BOOT_BOOTSTRAP_BYTES);
    /* Legacy callers preserve the existing identity; only an explicit
     * INSTALL policy may replace it with a caller-provided fresh UUID. */
    const uint8_t *uuid = identity && identity->policy == VENTOY_ANDROID_BOOT_UUID_INSTALL
        ? identity->disk_uuid : old_uuid;
    memcpy(mbr + VENTOY_ANDROID_BOOT_UUID_OFFSET, uuid, sizeof old_uuid);

    /* Write bounded batches, publishing bootstrap code only after the
     * entire core image has been flushed and verified. */
    uint64_t remaining = assets->core_image_size / 512;
    uint64_t lba = assets->core_start_sector;
    const uint8_t *data = assets->core_image;
    /* Updates must never overwrite upstream's reserved sectors 2040–2047. */
    if (identity && identity->policy == VENTOY_ANDROID_BOOT_UUID_PRESERVE &&
        remaining > VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE - lba)
        remaining = VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE - lba;
    while (remaining) {
        uint32_t count = remaining > 32 ? 32 : (uint32_t)remaining;
        rc = write_verified(io, lba, count, data);
        if (rc) return rc;
        lba += count;
        remaining -= count;
        data += (size_t)count * 512;
    }

    /* Recheck preserved MBR fields before publishing the new bootstrap. */
    rc = ventoy_android_read(io, 0, 1, current);
    if (rc) return rc;
    if (memcmp(current + 440, mbr + 440, 72)) return -EIO;
    if (memcmp(current + VENTOY_ANDROID_BOOT_UUID_OFFSET,
                           old_uuid, sizeof old_uuid)) return -EIO;
    return write_verified(io, 0, 1, mbr);
}

int ventoy_android_validate_boot_assets_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    const ventoy_android_boot_identity *identity) {
    int rc = ventoy_android_validate_existing_partition_plan(io, plan);
    if (rc) return rc;
    if (!identity || !assets || !assets->mbr_template || !assets->core_image ||
        assets->mbr_template_size != VENTOY_ANDROID_BOOT_SECTOR_BYTES ||
        !assets->core_image_size ||
        assets->core_image_size % VENTOY_ANDROID_BOOT_SECTOR_BYTES ||
        assets->mbr_template[510] != 0x55 || assets->mbr_template[511] != 0xaa)
        return -EINVAL;
    if (identity->policy == VENTOY_ANDROID_BOOT_UUID_INSTALL) {
        uint8_t nonzero = 0;
        for (size_t i = 0; i < sizeof identity->disk_uuid; ++i)
            nonzero |= identity->disk_uuid[i];
        if (!nonzero) return -EINVAL;
    } else if (identity->policy != VENTOY_ANDROID_BOOT_UUID_PRESERVE) {
        return -EINVAL;
    }
    bool gpt = plan->layout.style == VENTOY_ANDROID_GPT;
    uint64_t start = gpt ? VENTOY_ANDROID_BOOT_GPT_CORE_START
                         : VENTOY_ANDROID_BOOT_MBR_CORE_START;
    uint64_t count = assets->core_image_size / VENTOY_ANDROID_BOOT_SECTOR_BYTES;
    if (assets->core_start_sector != start ||
        count > VENTOY_ANDROID_BOOT_CORE_END_EXCLUSIVE - start ||
        start >= plan->layout.data_start ||
        count > plan->layout.data_start - start) return -ERANGE;
    if (gpt) {
        size_t patch = VENTOY_ANDROID_BOOT_GPT_CORE_PATCH_DISK_OFFSET -
            VENTOY_ANDROID_BOOT_GPT_CORE_START * VENTOY_ANDROID_BOOT_SECTOR_BYTES;
        if (assets->mbr_template[VENTOY_ANDROID_BOOT_GPT_MBR_PATCH_OFFSET] !=
                VENTOY_ANDROID_BOOT_GPT_MBR_PATCH_VALUE ||
            patch >= assets->core_image_size ||
            assets->core_image[patch] != VENTOY_ANDROID_BOOT_GPT_CORE_PATCH_VALUE)
            return -EINVAL;
    }
    return 0;
}

int ventoy_android_install_bootloader_with_identity(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    const ventoy_android_boot_identity *identity,
    bool explicitly_authorized) {
    if (!explicitly_authorized) return -EPERM;
    if (!identity) return -EINVAL;
    return install_bootloader(io, plan, assets, identity, true);
}

int ventoy_android_install_bootloader(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_assets *assets,
    bool explicitly_authorized) {
    return install_bootloader(io, plan, assets, NULL, explicitly_authorized);
}
