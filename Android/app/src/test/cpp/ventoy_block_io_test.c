#include "../../main/cpp/ventoy_block_io.h"
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(expr) do { if (!(expr)) { \
    fprintf(stderr, "Failed at line %d: %s\n", __LINE__, #expr); \
    return EXIT_FAILURE; } } while (0)

typedef struct {
    int reads, writes, flushes, cancelled, result;
    unsigned char disk[1024];
} fixture;

static int read_blocks(void *opaque, uint64_t lba, uint32_t count, void *buffer) {
    fixture *f = opaque;
    ++f->reads;
    if (f->result) return f->result;
    memcpy(buffer, f->disk + lba * 512, count * 512);
    return 0;
}

static int write_blocks(void *opaque, uint64_t lba, uint32_t count,
                        const void *buffer) {
    fixture *f = opaque;
    ++f->writes;
    if (f->result) return f->result;
    memcpy(f->disk + lba * 512, buffer, count * 512);
    return 0;
}

static int flush(void *opaque) {
    fixture *f = opaque;
    ++f->flushes;
    return f->result;
}

static int cancelled(void *opaque) {
    return ((fixture *)opaque)->cancelled;
}

int main(void) {
    fixture f = {0};
    ventoy_android_block_io io = {
        .context = &f, .sector_count = 2, .sector_size = 512,
        .read = read_blocks, .write = write_blocks,
        .flush = flush, .cancelled = cancelled
    };
    unsigned char input[512], output[512];
    memset(input, 0xa5, sizeof input);
    CHECK(ventoy_android_write(&io, 1, 1, input) == 0);
    CHECK(ventoy_android_read(&io, 1, 1, output) == 0);
    CHECK(memcmp(input, output, sizeof input) == 0);
    CHECK(ventoy_android_read(&io, 2, 1, output) == -ERANGE);
    CHECK(ventoy_android_write(&io, 1, 2, input) == -ERANGE);
    CHECK(ventoy_android_read(&io, UINT64_MAX, 1, output) == -ERANGE);
    CHECK(ventoy_android_read(&io, 0, 0, output) == -EINVAL);
    CHECK(ventoy_android_write(&io, 0, 1, NULL) == -EINVAL);
    CHECK(ventoy_android_read(NULL, 0, 1, output) == -EINVAL);
    CHECK(f.reads == 1 && f.writes == 1);
    f.cancelled = 1;
    CHECK(ventoy_android_read(&io, 0, 1, output) == -ECANCELED);
    CHECK(ventoy_android_write(&io, 0, 1, input) == -ECANCELED);
    CHECK(ventoy_android_flush(&io) == 0);
    CHECK(f.reads == 1 && f.writes == 1 && f.flushes == 1);
    f.cancelled = 0;
    f.result = -EIO;
    CHECK(ventoy_android_write(&io, 0, 1, input) == -EIO);
    CHECK(f.writes == 2);
    CHECK(ventoy_android_flush(&io) == -EIO);
    f.result = 1;
    CHECK(ventoy_android_read(&io, 0, 1, output) == -EIO);
    CHECK(ventoy_android_write(&io, 0, 1, input) == -EIO);
    CHECK(f.writes == 3);
    CHECK(ventoy_android_flush(&io) == -EIO);
    io.read = NULL;
    io.write = NULL;
    io.flush = NULL;
    CHECK(ventoy_android_read(&io, 0, 1, output) == -ENOSYS);
    CHECK(ventoy_android_write(&io, 0, 1, input) == -ENOSYS);
    CHECK(ventoy_android_flush(&io) == -ENOSYS);
    io.sector_size = 4096;
    CHECK(ventoy_android_read(&io, 0, 1, output) == -EINVAL);
    CHECK(ventoy_android_flush(&io) == -EINVAL);
    puts("Native block I/O regression tests passed");
    return EXIT_SUCCESS;
}
