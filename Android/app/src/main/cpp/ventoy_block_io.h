#ifndef VENTOY_ANDROID_BLOCK_IO_H
#define VENTOY_ANDROID_BLOCK_IO_H

#include <stdint.h>

/*
 * Android adapter boundary for ported Ventoy routines.
 * The caller owns context and the USB connection. No raw device path
 * or root privileges are assumed. Operations are synchronous.
 * Callbacks return zero on complete success or a negative error code.
 * A failed write may have modified the medium and must not be retried
 * automatically. The caller must validate geometry before any write.
 */
typedef struct {
    void *context;
    uint64_t sector_count;
    uint32_t sector_size;
    int (*read)(void *context, uint64_t lba, uint32_t count, void *buffer);
    int (*write)(void *context, uint64_t lba, uint32_t count, const void *buffer);
    int (*flush)(void *context);
    int (*cancelled)(void *context);
} ventoy_android_block_io;

/* Checked operations; buffers must hold count * sector_size bytes.
 * Cancellation is checked before dispatch; callbacks handle cancellation
 * during long transfers. Flush remains available after cancellation.
 */
#ifdef __cplusplus
extern "C" {
#endif

int ventoy_android_read(const ventoy_android_block_io *io, uint64_t lba,
                        uint32_t count, void *buffer);
int ventoy_android_write(const ventoy_android_block_io *io, uint64_t lba,
                         uint32_t count, const void *buffer);
int ventoy_android_flush(const ventoy_android_block_io *io);

#ifdef __cplusplus
}
#endif

#endif
