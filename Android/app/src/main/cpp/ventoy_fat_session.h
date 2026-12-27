/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef VENTOY_ANDROID_FAT_SESSION_H
#define VENTOY_ANDROID_FAT_SESSION_H

#include <stddef.h>
#include "ventoy_fat_adapter.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Opaque session owns its FAT adapter, but borrows the block I/O object.
 * Keep the block I/O object and its context alive until close returns.
 * Fatlib has global state: only one session may be active at a time.
 * Use the session from its opening thread; do not call fatlib directly
 * or bind another media adapter while a session is active.
 */
typedef struct ventoy_android_fat_session ventoy_android_fat_session;

/* Attach upstream fatlib to the validated EFI partition, read-only.
 * Set *session to NULL on failure and release any acquired resources.
 * Return zero or negative errno, including -EBUSY for an active session.
 * This is a library-level attachment, not an operating system mount.
 */
int ventoy_android_fat_session_open(
    const ventoy_android_block_io *io,
    const ventoy_android_disk_layout *layout,
    ventoy_android_fat_session **session);

/* Read at most capacity bytes from an absolute FAT file path.
 * Set *bytes_read to zero on failure. A short read at EOF is successful.
 * Return zero or negative errno. Close the internal file on every path.
 */
int ventoy_android_fat_session_read(
    ventoy_android_fat_session *session, const char *path,
    void *buffer, size_t capacity, size_t *bytes_read);

/* Check whether a regular file exists at an absolute FAT path.
 * Return 1 if present, 0 if absent, or negative errno on failure.
 */
int ventoy_android_fat_session_exists(
    ventoy_android_fat_session *session, const char *path);

/* Detach fatlib, unbind media callbacks and release the session.
 * Must be called on the opening thread. Accepts NULL as a no-op.
 * The session pointer is invalid after close returns.
 */
void ventoy_android_fat_session_close(
    ventoy_android_fat_session *session);

#ifdef __cplusplus
}
#endif
#endif
