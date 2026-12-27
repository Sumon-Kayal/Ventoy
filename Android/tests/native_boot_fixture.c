/* Host test helper: write/verify one fixture in an isolated exFAT partition file.
 * Reuses the upstream Ventoy exFAT library; never opens a block device.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include "exfat.h"

extern uint64_t g_vtoy_exfat_part_size;

#define FIXTURE "/ventoy-test.iso"
#define MAX_FIXTURE (64 * 1024 * 1024)
#define BUFFER_SIZE 65536

void ventoy_syslog_newline(int level, const char *format, ...)
{
    if (level == VLOG_DEBUG)
        return;
    va_list args;
    va_start(args, format);
    vfprintf(stderr, format, args);
    va_end(args);
    fputc('\n', stderr);
}

static int regular_open(const char *path, int flags, struct stat *st)
{
    if (lstat(path, st) < 0 || !S_ISREG(st->st_mode))
        return -1;
    int fd = open(path, flags | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0)
        return -1;
    if (fstat(fd, st) < 0 || !S_ISREG(st->st_mode)) {
        close(fd);
        return -1;
    }
    return fd;
}

static int transfer(struct exfat *fs, int payload, off_t length, int write)
{
    struct exfat_node *node = NULL;
    if (write) {
        /* mknod refuses an already existing file. */
        if (exfat_mknod(fs, FIXTURE) != 0)
            return 1;
    }
    if (exfat_lookup(fs, &node, FIXTURE) != 0 || !node)
        return 1;
    int rc = 1;
    if (!write && node->size != (uint64_t)length)
        goto done;
    uint8_t expected[BUFFER_SIZE], actual[BUFFER_SIZE];
    for (off_t offset = 0; offset < length; ) {
        size_t count = length - offset < BUFFER_SIZE ?
                       (size_t)(length - offset) : BUFFER_SIZE;
        if (pread(payload, expected, count, offset) != (ssize_t)count)
            goto done;
        if (write) {
            if (exfat_generic_pwrite(fs, node, expected, count, offset) != (ssize_t)count)
                goto done;
        } else {
            if (exfat_generic_pread(fs, node, actual, count, offset) != (ssize_t)count ||
                memcmp(expected, actual, count) != 0)
                goto done;
        }
        offset += (off_t)count;
    }
    if (write && (exfat_flush_node(fs, node) || exfat_flush_nodes(fs) ||
                  exfat_flush(fs) || exfat_fsync(fs->dev)))
        goto done;
    rc = 0;
done:
    exfat_put_node(fs, node);
    return rc;
}

int main(int argc, char **argv)
{
    if (argc != 3) {
        fprintf(stderr, "usage: native_boot_fixture PARTITION_FILE ISO_FILE\n");
        return 2;
    }
    struct stat partition_st, iso_st;
    int partition = regular_open(argv[1], O_RDWR, &partition_st);
    int payload = regular_open(argv[2], O_RDONLY, &iso_st);
    int rc = 1;
    if (partition < 0 || payload < 0 || iso_st.st_size <= 0 ||
        iso_st.st_size > MAX_FIXTURE || partition_st.st_size <= iso_st.st_size ||
        partition_st.st_size > 512 * 1024 * 1024 ||
        (partition_st.st_dev == iso_st.st_dev && partition_st.st_ino == iso_st.st_ino))
        goto done;
    /* The library reopens the verified regular file by descriptor, not its
     * original pathname, so a replacement path cannot redirect the write. */
    char descriptor[64];
    int n = snprintf(descriptor, sizeof(descriptor), "/proc/self/fd/%d", partition);
    if (n < 0 || (size_t)n >= sizeof(descriptor))
        goto done;
    /* The vendored Ventoy library reports its partition size via this global.
     * Its positioned reads/writes are relative to the standalone partition. */
    g_vtoy_exfat_part_size = (uint64_t)partition_st.st_size;
    struct exfat fs;
    if (exfat_mount(&fs, descriptor, "rw,repair=0,noatime") != 0)
        goto done;
    int result = transfer(&fs, payload, iso_st.st_size, 1);
    exfat_unmount(&fs);
    if (result || fsync(partition))
        goto done;
    /* Reopen read-only rather than accepting a cached file as evidence. */
    if (exfat_mount(&fs, descriptor, "ro,repair=0,noatime") != 0)
        goto done;
    rc = transfer(&fs, payload, iso_st.st_size, 0);
    exfat_unmount(&fs);
    if (!rc)
        puts("Fixture written and verified byte-for-byte after exFAT remount");
done:
    if (partition >= 0)
        close(partition);
    if (payload >= 0)
        close(payload);
    if (rc)
        fputs("Could not safely write and verify the disposable ISO fixture\n", stderr);
    return rc;
}
