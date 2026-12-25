#include "ventoy_block_io.h"
#include <errno.h>
#include <stddef.h>

static int validate(const ventoy_android_block_io *io, uint64_t lba,
                    uint32_t count, const void *buffer) {
    if (!io || !buffer || !count || io->sector_size != 512 ||
            !io->sector_count)
        return -EINVAL;
    if (lba >= io->sector_count || count > io->sector_count - lba ||
            count > SIZE_MAX / io->sector_size)
        return -ERANGE;
    if (io->cancelled && io->cancelled(io->context))
        return -ECANCELED;
    return 0;
}

int ventoy_android_read(const ventoy_android_block_io *io, uint64_t lba,
                        uint32_t count, void *buffer) {
    int rc = validate(io, lba, count, buffer);
    if (rc) return rc;
    if (!io->read) return -ENOSYS;
    rc = io->read(io->context, lba, count, buffer);
    return rc > 0 ? -EIO : rc;
}

int ventoy_android_write(const ventoy_android_block_io *io, uint64_t lba,
                         uint32_t count, const void *buffer) {
    int rc = validate(io, lba, count, buffer);
    if (rc) return rc;
    if (!io->write) return -ENOSYS;
    /* Never replay a failed write: the medium may already be modified. */
    rc = io->write(io->context, lba, count, buffer);
    return rc > 0 ? -EIO : rc;
}

int ventoy_android_flush(const ventoy_android_block_io *io) {
    if (!io || io->sector_size != 512 || !io->sector_count)
        return -EINVAL;
    if (!io->flush) return -ENOSYS;
    /* Permit flushing completed writes even after cancellation. */
    int rc = io->flush(io->context);
    return rc > 0 ? -EIO : rc;
}
