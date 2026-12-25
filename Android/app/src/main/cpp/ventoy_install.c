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
                             ventoy_android_install_plan *plan,
                             const ventoy_android_boot_identity *identity) {
    if (!io || !options || !plan) return -EINVAL;
    int rc = check_cancelled(io);
    if (rc) return rc;
    ventoy_android_partition_options partition = options->partition;
    if (partition.style == VENTOY_ANDROID_MBR) partition.efi_system_type = true;
    rc = ventoy_android_plan_partitions(io, &partition, &plan->partitions);
    if (rc) return rc;
    rc = validate_guids(options);
    if (rc) return rc;
    rc = ventoy_android_plan_exfat(io, &plan->partitions, &options->format, &plan->exfat);
    if (rc) return rc;
    rc = identity ? ventoy_android_validate_boot_assets_with_identity(io, &plan->partitions, &options->boot, identity)
                  : ventoy_android_validate_boot_assets(io, &plan->partitions, &options->boot);
    if (rc) return rc;
    rc = ventoy_android_validate_efi_assets(io, &plan->partitions, &options->efi);
    if (rc) return rc;
    return check_cancelled(io);
}

static int preflight_install(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    ventoy_android_install_plan *plan,
    const ventoy_android_boot_identity *identity) {
    if (!plan) return -EINVAL;
    memset(plan, 0, sizeof *plan);
    if (!io || !options) return -EINVAL;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    ventoy_android_install_plan candidate = {0};
    int rc = plan_installation(io, options, &candidate, identity);
    if (rc) return rc;
    rc = check_existing_scheme(io, &candidate.partitions);
    if (rc) return rc;
    rc = check_cancelled(io);
    if (rc) return rc;
    *plan = candidate;
    return 0;
}

/* Compare fields explicitly: structure padding is not part of a plan. */
static bool same_plan(const ventoy_android_install_plan *a,
                      const ventoy_android_install_plan *b) {
    const ventoy_android_disk_layout *x = &a->partitions.layout;
    const ventoy_android_disk_layout *y = &b->partitions.layout;
    const ventoy_android_exfat_layout *p = &a->exfat, *q = &b->exfat;
    return a->partitions.disk_sectors == b->partitions.disk_sectors &&
        a->partitions.efi_system_type == b->partitions.efi_system_type &&
        x->style == y->style && x->data_start == y->data_start &&
        x->data_sectors == y->data_sectors && x->efi_start == y->efi_start &&
        x->efi_sectors == y->efi_sectors &&
        x->reserved_tail_sectors == y->reserved_tail_sectors &&
        p->partition_start == q->partition_start &&
        p->partition_sectors == q->partition_sectors &&
        p->sectors_per_cluster == q->sectors_per_cluster &&
        p->fat_offset == q->fat_offset && p->fat_sectors == q->fat_sectors &&
        p->cluster_heap_offset == q->cluster_heap_offset &&
        p->cluster_count == q->cluster_count &&
        p->bitmap_first_cluster == q->bitmap_first_cluster &&
        p->upcase_first_cluster == q->upcase_first_cluster &&
        p->root_first_cluster == q->root_first_cluster;
}

static int enter_stage(const ventoy_android_block_io *io,
                       ventoy_android_install_result *state,
                       ventoy_android_install_stage stage,
                       ventoy_android_install_progress progress,
                       void *context) {
    state->stage = stage;
    if (progress) progress(context, stage);
    return check_cancelled(io);
}

static int verify_installation(const ventoy_android_block_io *io,
    const ventoy_android_install_options *options, const ventoy_android_install_plan *plan,
    const ventoy_android_boot_identity *identity);

static int install_internal(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    const ventoy_android_install_plan *plan,
    bool explicitly_authorized,
    ventoy_android_install_progress progress,
    void *progress_context,
    ventoy_android_install_result *result,
    const ventoy_android_boot_identity *identity,
    const uint8_t *approved_uuid) {
    ventoy_android_install_result state = {
        .stage = VENTOY_ANDROID_INSTALL_PREFLIGHT,
        .status = 0, .destructive_started = false
    };
    ventoy_android_install_plan current;
    int rc;
    if (!explicitly_authorized) { rc = -EPERM; goto done; }
    if (!io || !options || !plan) { rc = -EINVAL; goto done; }
    if (identity && (!approved_uuid || identity->policy != VENTOY_ANDROID_BOOT_UUID_INSTALL ||
        memcmp(identity->disk_uuid, approved_uuid, VENTOY_ANDROID_BOOT_UUID_BYTES))) {
        rc = -EINVAL; goto done;
    }
    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_PREFLIGHT,
                     progress, progress_context);
    if (rc) goto done;
    rc = preflight_install(io, options, &current, identity);
    if (rc) goto done;
    if (!same_plan(plan, &current)) { rc = -EINVAL; goto done; }

    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_PARTITIONS,
                     progress, progress_context);
    if (rc) goto done;
    state.destructive_started = true;
    rc = ventoy_android_write_partitions(io, &current.partitions,
        options->disk_guid, options->data_guid, options->efi_guid, true);
    if (rc) goto done;

    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_FORMAT,
                     progress, progress_context);
    if (rc) goto done;
    rc = ventoy_android_format_exfat(io, &current.partitions, &options->format, true);
    if (rc) goto done;

    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_EFI,
                     progress, progress_context);
    if (rc) goto done;
    rc = ventoy_android_install_efi(io, &current.partitions, &options->efi, true);
    if (rc) goto done;

    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_BOOTLOADER,
                     progress, progress_context);
    if (rc) goto done;
    rc = identity ? ventoy_android_install_bootloader_with_identity(io, &current.partitions, &options->boot, identity, true)
                  : ventoy_android_install_bootloader(io, &current.partitions, &options->boot, true);
    if (rc) goto done;

    rc = enter_stage(io, &state, VENTOY_ANDROID_INSTALL_VERIFY,
                     progress, progress_context);
    if (rc) goto done;
    rc = verify_installation(io, options, &current, identity);
    if (rc) goto done;
    rc = check_cancelled(io);
    if (rc) goto done;
    state.stage = VENTOY_ANDROID_INSTALL_COMPLETE;
    if (progress) progress(progress_context, state.stage);

done:
    state.status = rc;
    if (result) *result = state;
    return rc;
}

/* Bootloader installation replaces only the first 440 MBR bytes.
 * Disk signature and partition metadata are not part of the template. */
static int verify_bootloader(const ventoy_android_block_io *io,
                             const ventoy_android_boot_assets *assets,
                             const ventoy_android_boot_identity *identity) {
    uint8_t actual[32u * 512u];
    int rc = ventoy_android_read(io, 0, 1, actual);
    if (rc) return rc;
    uint8_t expected[VENTOY_ANDROID_BOOT_BOOTSTRAP_BYTES];
    memcpy(expected, assets->mbr_template, sizeof expected);
    memcpy(expected + VENTOY_ANDROID_BOOT_UUID_OFFSET,
           identity ? identity->disk_uuid : actual + VENTOY_ANDROID_BOOT_UUID_OFFSET,
           VENTOY_ANDROID_BOOT_UUID_BYTES);
    if (memcmp(actual, expected, sizeof expected)) return -EIO;
    if (actual[510] != 0x55 || actual[511] != 0xaa) return -EIO;
    const uint64_t sectors = assets->core_image_size / 512u;
    for (uint64_t offset = 0; offset < sectors;) {
        rc = check_cancelled(io);
        if (rc) return rc;
        uint64_t remaining = sectors - offset;
        uint32_t count = remaining > 32u ? 32u : (uint32_t)remaining;
        rc = ventoy_android_read(io, assets->core_start_sector + offset,
                                 count, actual);
        if (rc) return rc;
        if (memcmp(actual, assets->core_image + (size_t)offset * 512u,
                   (size_t)count * 512u)) return -EIO;
        offset += count;
    }
    return check_cancelled(io);
}

static int verify_installation(
    const ventoy_android_block_io *io,
    const ventoy_android_install_options *options,
    const ventoy_android_install_plan *plan,
    const ventoy_android_boot_identity *identity) {
    if (!io || !options || !plan) return -EINVAL;
    if (!io->read) return -ENOSYS;
    ventoy_android_install_plan current = {0};
    int rc = plan_installation(io, options, &current, identity);
    if (rc) return rc;
    if (!same_plan(plan, &current)) return -EINVAL;

    ventoy_android_disk_layout actual;
    rc = ventoy_android_inspect_layout(io, &actual);
    if (rc) return rc;
    const ventoy_android_disk_layout *expected = &current.partitions.layout;
    if (actual.style != expected->style ||
        actual.data_start != expected->data_start ||
        actual.data_sectors != expected->data_sectors ||
        actual.efi_start != expected->efi_start ||
        actual.efi_sectors != expected->efi_sectors ||
        actual.reserved_tail_sectors != expected->reserved_tail_sectors)
        return -EIO;
    if (actual.style == VENTOY_ANDROID_GPT) {
        /* The inspector already validates both GPT copies and their CRCs.
         * Compare the canonical primary identifiers to the requested ones. */
        uint8_t header[512], entries[512];
        rc = ventoy_android_read(io, 1, 1, header);
        if (rc) return rc;
        rc = ventoy_android_read(io, 2, 1, entries);
        if (rc) return rc;
        if (memcmp(header + 56, options->disk_guid, 16) ||
            memcmp(entries + 16, options->data_guid, 16) ||
            memcmp(entries + 128 + 16, options->efi_guid, 16))
            return -EIO;
    }
    rc = check_cancelled(io);
    if (rc) return rc;
    rc = ventoy_android_verify_exfat(io, &current.partitions, &options->format);
    if (rc) return rc;
    rc = check_cancelled(io);
    if (rc) return rc;
    rc = ventoy_android_verify_efi(io, &current.partitions, &options->efi);
    if (rc) return rc;
    rc = check_cancelled(io);
    if (rc) return rc;
    return verify_bootloader(io, &options->boot, identity);
}

int ventoy_android_preflight_install(const ventoy_android_block_io *io,
    const ventoy_android_install_options *options, ventoy_android_install_plan *plan) {
    return preflight_install(io, options, plan, NULL);
}

int ventoy_android_install(const ventoy_android_block_io *io,
    const ventoy_android_install_options *options, const ventoy_android_install_plan *plan,
    bool authorized, ventoy_android_install_progress progress, void *context,
    ventoy_android_install_result *result) {
    return install_internal(io, options, plan, authorized, progress, context, result, NULL, NULL);
}

int ventoy_android_verify_installation(const ventoy_android_block_io *io,
    const ventoy_android_install_options *options, const ventoy_android_install_plan *plan) {
    return verify_installation(io, options, plan, NULL);
}

int ventoy_android_preflight_install_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    ventoy_android_install_identity_plan *plan) {
    if (!plan) return -EINVAL;
    memset(plan, 0, sizeof *plan);
    if (!options || options->identity.policy != VENTOY_ANDROID_BOOT_UUID_INSTALL)
        return -EINVAL;
    int rc = preflight_install(io, &options->options, &plan->layout, &options->identity);
    if (rc) return rc;
    memcpy(plan->disk_uuid, options->identity.disk_uuid, sizeof plan->disk_uuid);
    return 0;
}

int ventoy_android_install_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    const ventoy_android_install_identity_plan *plan, bool authorized,
    ventoy_android_install_progress progress, void *context,
    ventoy_android_install_result *result) {
    if (!authorized || !options || !plan) {
        int rc = authorized ? -EINVAL : -EPERM;
        if (result) *result = (ventoy_android_install_result){
            .stage = VENTOY_ANDROID_INSTALL_PREFLIGHT, .status = rc,
            .destructive_started = false};
        return rc;
    }
    return install_internal(io, &options->options, &plan->layout, authorized,
        progress, context, result, &options->identity, plan->disk_uuid);
}

int ventoy_android_verify_installation_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_install_identity_options *options,
    const ventoy_android_install_identity_plan *plan) {
    if (!options || !plan || options->identity.policy != VENTOY_ANDROID_BOOT_UUID_INSTALL ||
        memcmp(options->identity.disk_uuid, plan->disk_uuid, sizeof plan->disk_uuid))
        return -EINVAL;
    return verify_installation(io, &options->options, &plan->layout, &options->identity);
}
