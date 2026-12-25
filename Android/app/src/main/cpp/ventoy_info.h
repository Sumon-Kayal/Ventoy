/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_INFO_H
#define VENTOY_ANDROID_INFO_H

#include "ventoy_fat_session.h"

#ifdef __cplusplus
extern "C" {
#endif

#define VENTOY_ANDROID_VERSION_CAPACITY 64

typedef enum {
    VENTOY_ANDROID_SECURE_BOOT_UNKNOWN = 0,
    VENTOY_ANDROID_SECURE_BOOT_DISABLED,
    VENTOY_ANDROID_SECURE_BOOT_ENABLED
} ventoy_android_secure_boot_status;

typedef struct {
    ventoy_android_disk_layout layout;
    char version[VENTOY_ANDROID_VERSION_CAPACITY];
    /* Installation configuration inferred from EFI files, not the
     * firmware's current Secure Boot state or signature verification. */
    ventoy_android_secure_boot_status secure_boot;
} ventoy_android_installation_info;

/* Inspect the disk layout, attach its EFI partition read-only, and
 * retrieve the installed version and Secure Boot configuration.
 *
 * A successful result requires a recognized layout and a valid,
 * NUL-terminated VENTOY_VERSION value from the EFI filesystem.
 * Secure Boot may remain UNKNOWN if its configuration cannot be
 * established reliably. Layout and file markers are identification
 * evidence, not proof of authenticity or bootability.
 *
 * Return zero on success or negative errno on failure. Clear *info
 * on failure when non-NULL. Release all filesystem session resources
 * before returning, including on cancellation or media errors.
 * The caller retains ownership of io and its context.
 * No disk writes, formatting, or partition repairs are permitted.
 */
int ventoy_android_inspect_installation(
    const ventoy_android_block_io *io,
    ventoy_android_installation_info *info);

#ifdef __cplusplus
}
#endif
#endif
