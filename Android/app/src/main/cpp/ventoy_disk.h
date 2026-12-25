/* SPDX-License-Identifier: GPL-3.0-or-later
 * Android adaptation of Ventoy disk inspection.
 * Upstream: LinuxGUI/Ventoy2Disk/Core/ventoy_disk.c
 * Copyright (c) 2021, longpanda <admin@ventoy.net>
 */
#ifndef VENTOY_ANDROID_DISK_H
#define VENTOY_ANDROID_DISK_H

#include "ventoy_block_io.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef enum {
    VENTOY_ANDROID_MBR = 1,
    VENTOY_ANDROID_GPT = 2
} ventoy_android_partition_style;

typedef struct {
    ventoy_android_partition_style style;
    uint64_t data_start;
    uint64_t data_sectors;
    uint64_t efi_start;
    uint64_t efi_sectors;
    uint64_t reserved_tail_sectors;
} ventoy_android_disk_layout;

/* Read-only layout inspection through the caller-owned block adapter.
 * Return zero for a matching layout, -ENOENT for an absent layout,
 * or another negative errno for malformed metadata or I/O failure.
 * A matching layout alone does not authenticate a Ventoy installation.
 * On failure, the output is cleared. Only 512-byte sectors are supported.
 */
int ventoy_android_inspect_layout(const ventoy_android_block_io *io,
                                  ventoy_android_disk_layout *layout);

#ifdef __cplusplus
}
#endif
#endif
