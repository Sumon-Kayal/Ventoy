/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_install.h"
#include <errno.h>
#include <string.h>

static int check_cancelled(const ventoy_android_block_io *io) {
    return io->cancelled && io->cancelled(io->context) ? -ECANCELED : 0;
}

static int validate_guids(const ventoy_android_install_options *options) {
    if (options->partition.style != VENTOY_ANDROID_GPT) return 0;
    static const uint8_t zero[16] = {0};
    const uint8_t *a = options->disk_guid;
    const uint8_t *b = options->data_guid;
    const uint8_t *c = options->efi_guid;
    if (!memcmp(a, zero, 16) || !memcmp(b, zero, 16) ||
        !memcmp(c, zero, 16) || !memcmp(a, b, 16) ||
        !memcmp(a, c, 16) || !memcmp(b, c, 16)) return -EINVAL;
    return 0;
}

/* Mirror the partition writer's GPT-to-MBR restriction, including stale
 * backup headers. Also reject a protective MBR even if GPT headers are
 * damaged. Fresh GPT installation may replace an existing MBR or GPT. */
static int check_existing_scheme(const ventoy_android_block_io *io,
                                 const ventoy_android_partition_plan *plan) {
    uint8_t sector[512];
    int rc = ventoy_android_read(io, 0, 1, sector);
    if (rc) return rc;
    if (plan->layout.style == VENTOY_ANDROID_GPT) return 0;
    if (sector[510] == 0x55 && sector[511] == 0xaa) {
        for (unsigned i = 0; i < 4; ++i)
            if (sector[446 + i * 16 + 4] == 0xee) return -EINVAL;
    }
    rc = ventoy_android_read(io, 1, 1, sector);
    if (rc) return rc;
    if (!memcmp(sector, "EFI PART", 8)) return -EINVAL;
    rc = ventoy_android_read(io, io->sector_count - 1, 1, sector);
    if (rc) return rc;
    if (!memcmp(sector, "EFI PART", 8)) return -EINVAL;
    return 0;
}

/* Shared option validation for preflight and future read-only verification.
 * Does not require mutation callbacks or inspect the current disk scheme. */
static int plan_installation(const ventoy_android_block_io *io,
                             const ventoy_android_install_options *options,
                             ventoy_android_install_plan *plan) {
    if (!io || !options || !plan) return -EINVAL;
    int rc = check_cancelled(io);
    if (rc) return rc;
    rc = ventoy_android_plan_partitions(io, &options->partition, &plan->partitions);
    if (rc) return rc;
    rc = validate_guids(options);
    if (rc) return rc;
    rc = ventoy_android_plan_exfat(io, &plan->partitions, &options->format, &plan->exfat);
    if (rc) return rc;
    rc = ventoy_android_validate_boot_assets(io, &plan->partitions, &options->boot);
    if (rc) return rc;
    rc = ventoy_android_validate_efi_assets(io, &plan->partitions, &options->efi);
    if (rc) return rc;
    return check_cancelled(io);
}

int ventoy_android_preflight_install(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    ventoy_android_install_plan *plan) {
    if (!plan) return -EINVAL;
    memset(plan, 0, sizeof *plan);
    if (!io || !options) return -EINVAL;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    ventoy_android_install_plan candidate = {0};
    int rc = plan_installation(io, options, &candidate);
    if (rc) return rc;
    rc = check_existing_scheme(io, &candidate.partitions);
    if (rc) return rc;
    rc = check_cancelled(io);
    if (rc) return rc;
    *plan = candidate;
    return 0;
}
