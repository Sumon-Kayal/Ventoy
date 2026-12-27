/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_fat_session.h"
#include <errno.h>
#include <limits.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "fat_filelib.h"
#include "fat_access.h"

struct ventoy_android_fat_session {
    ventoy_android_fat_adapter adapter;
    pthread_t owner;
    int media_error;
};

static pthread_mutex_t session_lock = PTHREAD_MUTEX_INITIALIZER;
static ventoy_android_fat_session *active;

/* Fatlib uses unsigned long for uint32 on some 32-bit targets. */
static int media_read(uint32 sector, uint8 *buffer, uint32 count) {
    if (!active) return 0;
    int rc = ventoy_android_fat_read(&active->adapter, sector, count, buffer);
    if (rc && !active->media_error) active->media_error = rc;
    return rc == 0;
}

static int guard_traversal(int corrupt) {
    if (!active) return 1;
    const ventoy_android_block_io *io = active->adapter.io;
    if (!active->media_error) {
        if (io->cancelled && io->cancelled(io->context))
            active->media_error = -ECANCELED;
        else if (corrupt) active->media_error = -EIO;
    }
    return active->media_error != 0;
}

static int lock_session(ventoy_android_fat_session *session) {
    int rc = pthread_mutex_lock(&session_lock);
    if (rc) return -rc;
    if (!session || session != active) rc = EINVAL;
    else if (!pthread_equal(session->owner, pthread_self())) rc = EPERM;
    if (rc) pthread_mutex_unlock(&session_lock);
    return -rc;
}

static int valid_path(const char *path) {
    return path && path[0] == '/' && path[1] &&
           strlen(path) < FATFS_MAX_LONG_FILENAME;
}

int ventoy_android_fat_session_open(
    const ventoy_android_block_io *io,
    const ventoy_android_disk_layout *layout,
    ventoy_android_fat_session **session) {
    if (!session) return -EINVAL;
    *session = NULL;
    int rc = pthread_mutex_lock(&session_lock);
    if (rc) return -rc;
    if (active) {
        pthread_mutex_unlock(&session_lock);
        return -EBUSY;
    }
    ventoy_android_fat_session *s = calloc(1, sizeof *s);
    if (!s) {
        pthread_mutex_unlock(&session_lock);
        return -ENOMEM;
    }
    rc = ventoy_android_fat_init(&s->adapter, io, layout);
    if (!rc) rc = ventoy_android_fat_bind(&s->adapter);
    if (rc) {
        free(s);
        pthread_mutex_unlock(&session_lock);
        return rc;
    }
    s->owner = pthread_self();
    active = s;
    fl_init();
    fatfs_set_traversal_guard(guard_traversal);
    fl_attach_locks(NULL, NULL);
    if (fl_attach_media(media_read, NULL) != FAT_INIT_OK || s->media_error) {
        rc = s->media_error ? s->media_error : -EINVAL;
        fatfs_set_traversal_guard(NULL);
        fl_shutdown();
        ventoy_android_fat_unbind();
        active = NULL;
        free(s);
    } else {
        *session = s;
    }
    pthread_mutex_unlock(&session_lock);
    return rc;
}

int ventoy_android_fat_session_read(
    ventoy_android_fat_session *session, const char *path,
    void *buffer, size_t capacity, size_t *bytes_read) {
    if (!bytes_read) return -EINVAL;
    *bytes_read = 0;
    if (!valid_path(path) || (!buffer && capacity)) return -EINVAL;
    int rc = lock_session(session);
    if (rc) return rc;
    session->media_error = 0;
    FL_FILE *file = fl_fopen(path, "rb");
    if (!file) rc = session->media_error ? session->media_error : -ENOENT;
    else {
        size_t wanted = capacity;
        if (wanted > file->filelength) wanted = file->filelength;
        size_t done = 0;
        while (done < wanted) {
            size_t remaining = wanted - done;
            int chunk = remaining > 65536 ? 65536 : (int)remaining;
            int n = fl_fread((uint8_t *)buffer + done, 1, chunk, file);
            if (session->media_error || n != chunk) {
                rc = session->media_error ? session->media_error : -EIO;
                break;
            }
            done += (size_t)n;
        }
        fl_fclose(file);
        if (!rc && session->media_error) rc = session->media_error;
        if (!rc) *bytes_read = done;
    }
    pthread_mutex_unlock(&session_lock);
    return rc;
}

int ventoy_android_fat_session_exists(
    ventoy_android_fat_session *session, const char *path) {
    if (!valid_path(path)) return -EINVAL;
    int rc = lock_session(session);
    if (rc) return rc;
    session->media_error = 0;
    void *file = fl_fopen(path, "rb");
    rc = file ? 1 : 0;
    if (file) fl_fclose(file);
    if (session->media_error) rc = session->media_error;
    pthread_mutex_unlock(&session_lock);
    return rc;
}

void ventoy_android_fat_session_close(ventoy_android_fat_session *session) {
    if (lock_session(session)) return;
    fatfs_set_traversal_guard(NULL);
    fl_shutdown();
    ventoy_android_fat_unbind();
    active = NULL;
    free(session);
    pthread_mutex_unlock(&session_lock);
}
