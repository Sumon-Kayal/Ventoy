/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_EXFAT_UPCASE_H
#define VENTOY_ANDROID_EXFAT_UPCASE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Reuse the existing GPL exFAT asset; compile its original uctc.c once.
 * Do not modify the upstream array or duplicate its contents. */
#include "../../../../../LinuxGUI/Ventoy2Disk/Lib/exfat/src/mkfs/uctc.h"

#define VENTOY_ANDROID_EXFAT_UPCASE_SIZE 5836u
#define VENTOY_ANDROID_EXFAT_UPCASE_CHECKSUM UINT32_C(0xe619d30d)

static inline bool ventoy_android_exfat_upcase_valid(
    const uint8_t *data, size_t size) {
    if (!data || size != VENTOY_ANDROID_EXFAT_UPCASE_SIZE) return false;
    uint32_t checksum = 0;
    for (size_t i = 0; i < size; ++i)
        checksum = ((checksum >> 1) | (checksum << 31)) + data[i];
    return checksum == VENTOY_ANDROID_EXFAT_UPCASE_CHECKSUM;
}

/* Return a read-only view of the standard compressed UTF-16LE table,
 * or NULL if its integrity check fails. The checksum detects corruption,
 * not malicious substitution or authenticity. */
static inline const uint8_t *ventoy_android_exfat_upcase_data(void) {
    return ventoy_android_exfat_upcase_valid(upcase_table, sizeof upcase_table)
        ? upcase_table : NULL;
}

#endif
