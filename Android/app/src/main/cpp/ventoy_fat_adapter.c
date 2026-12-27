/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_fat_adapter.h"
#include <errno.h>
#include <stddef.h>
#include <string.h>
#include <pthread.h>

static pthread_mutex_t binding_lock = PTHREAD_MUTEX_INITIALIZER;
static const ventoy_android_fat_adapter *bound_adapter;

static int valid(const ventoy_android_fat_adapter *a) {
    return a && a->io && a->io->sector_size == 512 &&
           a->io->read && a->sector_count &&
           a->start_sector < a->io->sector_count &&
           a->sector_count <= a->io->sector_count - a->start_sector;
}

int ventoy_android_fat_init(ventoy_android_fat_adapter *adapter,
                            const ventoy_android_block_io *io,
                            const ventoy_android_disk_layout *layout) {
    if (!adapter) return -EINVAL;
    memset(adapter, 0, sizeof *adapter);
    if (!io || !layout ||
        (layout->style != VENTOY_ANDROID_MBR &&
         layout->style != VENTOY_ANDROID_GPT) ||
        layout->efi_start < 2048 || layout->efi_sectors != 65536)
        return -EINVAL;
    ventoy_android_fat_adapter candidate = {
        .io = io, .start_sector = layout->efi_start,
        .sector_count = layout->efi_sectors
    };
    if (!valid(&candidate)) return -EINVAL;
    *adapter = candidate;
    return 0;
}

int ventoy_android_fat_read(const ventoy_android_fat_adapter *adapter,
                            uint64_t sector, uint32_t count, void *buffer) {
    if (!valid(adapter) || !buffer || !count) return -EINVAL;
    if (sector >= adapter->sector_count ||
        count > adapter->sector_count - sector ||
        (uint64_t)count * 512u > SIZE_MAX) return -ERANGE;
    return ventoy_android_read(adapter->io, adapter->start_sector + sector,
                               count, buffer);
}

int ventoy_android_fat_bind(const ventoy_android_fat_adapter *adapter) {
    if (!valid(adapter)) return -EINVAL;
    int rc = pthread_mutex_lock(&binding_lock);
    if (rc) return -rc;
    if (bound_adapter) rc = EBUSY;
    else bound_adapter = adapter;
    pthread_mutex_unlock(&binding_lock);
    return -rc;
}

void ventoy_android_fat_unbind(void) {
    if (pthread_mutex_lock(&binding_lock)) return;
    bound_adapter = NULL;
    pthread_mutex_unlock(&binding_lock);
}

int ventoy_android_fat_media_read(uint32_t sector, uint8_t *buffer,
                                  uint32_t count) {
    if (pthread_mutex_lock(&binding_lock)) return 0;
    int rc = ventoy_android_fat_read(bound_adapter, sector, count, buffer);
    pthread_mutex_unlock(&binding_lock);
    return rc == 0 ? 1 : 0;
}
