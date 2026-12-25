/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_info.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>

#define CONFIG_LIMIT (1024u * 1024u)

static int version_char(unsigned char c) {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') ||
           (c >= 'A' && c <= 'Z') || c == '.' || c == '-' || c == '_';
}

static int parse_version(const char *buf, size_t size, char *version) {
    static const char key[] = "VENTOY_VERSION=";
    size_t pos = 0;
    while (pos < size) {
        size_t end = pos;
        while (end < size && buf[end] != '\n') ++end;
        size_t p = pos;
        while (p < end && (buf[p] == ' ' || buf[p] == '\t')) ++p;
        if (end - p >= 4 && !memcmp(buf + p, "set ", 4)) {
            p += 4;
            while (p < end && (buf[p] == ' ' || buf[p] == '\t')) ++p;
        }
        if (end - p >= sizeof key - 1 &&
            !memcmp(buf + p, key, sizeof key - 1)) {
            p += sizeof key - 1;
            char quote = 0;
            if (p < end && (buf[p] == '"' || buf[p] == '\'')) quote = buf[p++];
            size_t start = p;
            while (p < end && version_char((unsigned char)buf[p])) ++p;
            size_t len = p - start;
            if (!len || buf[start] < '0' || buf[start] > '9' ||
                len >= VENTOY_ANDROID_VERSION_CAPACITY) return -EINVAL;
            if (quote) {
                if (p == end || buf[p] != quote) return -EINVAL;
                ++p;
            }
            while (p < end && (buf[p] == ' ' || buf[p] == '\t' || buf[p] == '\r')) ++p;
            if (p != end && buf[p] != '#') return -EINVAL;
            memcpy(version, buf + start, len);
            version[len] = '\0';
            return 0;
        }
        pos = end < size ? end + 1 : end;
    }
    return -ENOENT;
}

int ventoy_android_inspect_installation(
    const ventoy_android_block_io *io,
    ventoy_android_installation_info *info) {
    if (!info) return -EINVAL;
    memset(info, 0, sizeof *info);
    ventoy_android_installation_info result = {0};
    int rc = ventoy_android_inspect_layout(io, &result.layout);
    if (rc) return rc;
    ventoy_android_fat_session *session = NULL;
    rc = ventoy_android_fat_session_open(io, &result.layout, &session);
    if (rc) return rc;
    char *config = malloc(CONFIG_LIMIT + 1u);
    if (!config) {
        rc = -ENOMEM;
        goto cleanup;
    }
    size_t size = 0;
    rc = ventoy_android_fat_session_read(session, "/grub/grub.cfg",
                                         config, CONFIG_LIMIT + 1u, &size);
    if (!rc && size > CONFIG_LIMIT) rc = -EFBIG;
    if (!rc) rc = parse_version(config, size, result.version);
    free(config);
    if (rc) goto cleanup;

    /* Match upstream's x86-64 Secure Boot configuration marker. */
    int marker = ventoy_android_fat_session_exists(session,
                                                  "/EFI/BOOT/grubx64_real.efi");
    if (marker < 0) {
        rc = marker;
        goto cleanup;
    }
    if (marker) {
        result.secure_boot = VENTOY_ANDROID_SECURE_BOOT_ENABLED;
    } else {
        marker = ventoy_android_fat_session_exists(session, "/EFI/BOOT/BOOTX64.EFI");
        if (marker < 0) {
            rc = marker;
            goto cleanup;
        }
        result.secure_boot = marker ? VENTOY_ANDROID_SECURE_BOOT_DISABLED :
                                     VENTOY_ANDROID_SECURE_BOOT_UNKNOWN;
    }
    if (io->cancelled && io->cancelled(io->context)) rc = -ECANCELED;
cleanup:
    ventoy_android_fat_session_close(session);
    if (!rc) *info = result;
    return rc;
}
