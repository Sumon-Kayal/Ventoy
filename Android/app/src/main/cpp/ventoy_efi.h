/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_EFI_H
#define VENTOY_ANDROID_EFI_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "ventoy_partition.h"

#ifdef __cplusplus
extern "C" {
#endif

#define VENTOY_ANDROID_EFI_SECTORS UINT32_C(65536)
#define VENTOY_ANDROID_EFI_IMAGE_BYTES (UINT32_C(65536) * UINT32_C(512))
#define VENTOY_ANDROID_EFI_BATCH_SECTORS 32u
#define VENTOY_ANDROID_EFI_SHA256_BYTES 32u

typedef enum {
    VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED = 0,
    VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED = 1
} ventoy_android_efi_secure_boot;

/* Borrowed, immutable, fully decompressed upstream VTOYEFI image.
 * The caller must supply a trusted, independently obtained SHA-256 digest
 * for the exact prepared image, including any Secure Boot customization.
 * A digest supplied by an untrusted image itself does not authenticate it.
 * The configuration describes the prepared image, not firmware state.
 * The implementation must reject unsupported or inconsistent configurations
 * rather than silently changing EFI files or claiming Secure Boot support.
 * No decompression or image mutation is performed by this interface. */
typedef struct {
    const uint8_t *image;
    size_t image_size;
    uint8_t expected_sha256[VENTOY_ANDROID_EFI_SHA256_BYTES];
    ventoy_android_efi_secure_boot secure_boot;
} ventoy_android_efi_assets;

/* Validate a supported existing or canonical 512-byte-sector partition plan,
 * exact image size,
 * SHA-256 integrity and supported EFI image structure/configuration.
 * No device writes. Return zero on success or negative errno on failure.
 * Reject null inputs, invalid geometry, malformed images and unknown modes. */
int ventoy_android_validate_efi_assets(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets);

/* Destructive internal operation: install only within the planned 32 MiB
 * EFI partition. Caller must confirm device identity and capacity, obtain
 * exclusive access, keep the assets immutable, and explicitly authorize.
 * Reject unauthorized requests before I/O. Validate all assets and required
 * callbacks and inspect matching on-disk partition geometry before writing.
 * Use bounded partition-relative batches, flush each completed write and
 * compare its exact read-back contents. Stop on cancellation or first error;
 * never replay failed writes. Do not modify the data partition, bootloader,
 * partition tables or reserved space. No rollback or atomicity guarantee.
 * Return zero only after successful writes, flushes and verification. */
int ventoy_android_install_efi(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets,
    bool explicitly_authorized);

/* Read-only exact comparison of the installed EFI partition with the trusted
 * prepared image. Validate geometry and assets first, then compare bounded
 * reads, propagating cancellation and I/O errors. No write or flush callback
 * required. This is not a general FAT checker or a bootability/signature test.
 * Caller must prevent concurrent modification throughout verification. */
int ventoy_android_verify_efi(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets);

#ifdef __cplusplus
}
#endif
#endif
