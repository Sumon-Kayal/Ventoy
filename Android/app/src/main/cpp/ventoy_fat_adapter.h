/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_FAT_ADAPTER_H
#define VENTOY_ANDROID_FAT_ADAPTER_H

#include "ventoy_disk.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Caller-owned adapter. The underlying block I/O object must remain valid
 * throughout the adapter lifetime. Initialize before use and do not mutate
 * its fields while attached to a filesystem library.
 */
typedef struct {
    const ventoy_android_block_io *io;
    uint64_t start_sector;
    uint64_t sector_count;
} ventoy_android_fat_adapter;

/* Initialize a read-only view of the inspected EFI partition.
 * Validate 512-byte geometry and partition bounds. Clear adapter on failure.
 * Return zero on success or a negative errno.
 */
int ventoy_android_fat_init(ventoy_android_fat_adapter *adapter,
                            const ventoy_android_block_io *io,
                            const ventoy_android_disk_layout *layout);

/* Read partition-relative sectors through the underlying block adapter.
 * Reject requests outside the EFI partition and propagate I/O errors.
 * Buffer must hold count * 512 bytes. Return zero or a negative errno.
 */
int ventoy_android_fat_read(const ventoy_android_fat_adapter *adapter,
                            uint64_t sector, uint32_t count, void *buffer);

/* Callback compatible with upstream fatlib media-read signature.
 * Return 1 on success, 0 on failure. Binding to fatlib's global callback
 * state must be serialized and detached before the adapter is destroyed.
 * The implementation must not expose a writable media callback.
 */
int ventoy_android_fat_media_read(uint32_t sector, uint8_t *buffer,
                                  uint32_t count);

/* Bind a caller-owned adapter to the media callback. Return zero or
 * negative errno (including -EBUSY if another adapter is bound).
 * Callers must serialize bind, filesystem operations and unbind.
 */
int ventoy_android_fat_bind(const ventoy_android_fat_adapter *adapter);
void ventoy_android_fat_unbind(void);

#ifdef __cplusplus
}
#endif
#endif
