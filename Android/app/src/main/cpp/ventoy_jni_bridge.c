#include <jni.h>
#include <errno.h>
#include <stdint.h>
#include "ventoy_block_io.h"
#include "ventoy_info.h"

/* Synchronous, thread-local JNI adapter. Never retain these references
 * beyond the native invocation or transfer ownership of the USB device. */
typedef struct {
    JNIEnv *env;
    jobject device;
    jmethodID read;
} java_block_context;

static int java_read(void *opaque, uint64_t lba, uint32_t count, void *buffer) {
    java_block_context *ctx = opaque;
    JNIEnv *env = ctx->env;
    if (lba > INT64_MAX || count > INT32_MAX / 512)
        return -ERANGE;
    jsize length = (jsize)(count * 512);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (!bytes) return -ENOMEM;
    (*env)->CallVoidMethod(env, ctx->device, ctx->read,
                         (jlong)lba, (jint)count, bytes, (jint)0);
    if (!(*env)->ExceptionCheck(env))
        (*env)->GetByteArrayRegion(env, bytes, 0, length, buffer);
    (*env)->DeleteLocalRef(env, bytes);
    /* Preserve Java exceptions, including cancellation and USB errors. */
    return (*env)->ExceptionCheck(env) ? -EIO : 0;
}

JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_readNative(
        JNIEnv *env, jclass clazz, jobject device, jlong lba,
        jint count, jobject destination) {
    (void)clazz;
    if (!device || !destination || lba < 0 || count <= 0)
        return -EINVAL;
    void *buffer = (*env)->GetDirectBufferAddress(env, destination);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, destination);
    if (!buffer || capacity < (jlong)count * 512)
        return -EINVAL;
    jclass type = (*env)->GetObjectClass(env, device);
    if (!type) return -EIO;
    jmethodID blocks = (*env)->GetMethodID(env, type, "getBlockCount", "()J");
    if (!blocks) return -EIO;
    jmethodID size = (*env)->GetMethodID(env, type, "getBlockSize", "()I");
    if (!size) return -EIO;
    jmethodID read = (*env)->GetMethodID(env, type, "readBlocks", "(JI[BI)V");
    if (!read) return -EIO;
    jlong sectors = (*env)->CallLongMethod(env, device, blocks);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    jint sector_size = (*env)->CallIntMethod(env, device, size);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (sectors <= 0 || sector_size != 512) return -EINVAL;
    java_block_context ctx = {env, device, read};
    ventoy_android_block_io io = {
        .context = &ctx,
        .sector_count = (uint64_t)sectors,
        .sector_size = (uint32_t)sector_size,
        .read = java_read
    };
    return ventoy_android_read(&io, (uint64_t)lba, (uint32_t)count, buffer);
}

/* Only internal callers with explicit write authorization may invoke this
 * entry point. Java performs cache synchronization and read-back verification.
 * Never retry a failed write. */
static int java_write(void *opaque, uint64_t lba, uint32_t count,
                      const void *buffer) {
    java_block_context *ctx = opaque;
    JNIEnv *env = ctx->env;
    if (lba > INT64_MAX || count > INT32_MAX / 512)
        return -ERANGE;
    jsize length = (jsize)(count * 512);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (!bytes) return -ENOMEM;
    (*env)->SetByteArrayRegion(env, bytes, 0, length, buffer);
    if (!(*env)->ExceptionCheck(env))
        (*env)->CallVoidMethod(env, ctx->device, ctx->read,
                             (jlong)lba, (jint)count, bytes, (jint)0);
    (*env)->DeleteLocalRef(env, bytes);
    return (*env)->ExceptionCheck(env) ? -EIO : 0;
}

JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_writeNative(
        JNIEnv *env, jclass clazz, jobject device, jlong lba,
        jint count, jobject source) {
    (void)clazz;
    if (!device || !source || lba < 0 || count <= 0)
        return -EINVAL;
    const void *buffer = (*env)->GetDirectBufferAddress(env, source);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, source);
    if (!buffer || capacity < (jlong)count * 512)
        return -EINVAL;
    jclass type = (*env)->GetObjectClass(env, device);
    if (!type) return -EIO;
    jmethodID blocks = (*env)->GetMethodID(env, type, "getBlockCount", "()J");
    if (!blocks) return -EIO;
    jmethodID size = (*env)->GetMethodID(env, type, "getBlockSize", "()I");
    if (!size) return -EIO;
    jmethodID write = (*env)->GetMethodID(env, type, "writeBlocksVerified", "(JI[BI)V");
    if (!write) return -EIO;
    jlong sectors = (*env)->CallLongMethod(env, device, blocks);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    jint sector_size = (*env)->CallIntMethod(env, device, size);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (sectors <= 0 || sector_size != 512) return -EINVAL;
    java_block_context ctx = {env, device, write};
    ventoy_android_block_io io = {
        .context = &ctx,
        .sector_count = (uint64_t)sectors,
        .sector_size = (uint32_t)sector_size,
        .write = java_write
    };
    return ventoy_android_write(&io, (uint64_t)lba, (uint32_t)count, buffer);
}

static int java_flush(void *opaque) {
    java_block_context *ctx = opaque;
    JNIEnv *env = ctx->env;
    (*env)->CallVoidMethod(env, ctx->device, ctx->read);
    return (*env)->ExceptionCheck(env) ? -EIO : 0;
}

JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_flushNative(
        JNIEnv *env, jclass clazz, jobject device) {
    (void)clazz;
    if (!device) return -EINVAL;
    jclass type = (*env)->GetObjectClass(env, device);
    if (!type) return -EIO;
    jmethodID blocks = (*env)->GetMethodID(env, type, "getBlockCount", "()J");
    if (!blocks) return -EIO;
    jmethodID size = (*env)->GetMethodID(env, type, "getBlockSize", "()I");
    if (!size) return -EIO;
    jmethodID flush = (*env)->GetMethodID(env, type, "flushCache", "()V");
    if (!flush) return -EIO;
    jlong sectors = (*env)->CallLongMethod(env, device, blocks);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    jint sector_size = (*env)->CallIntMethod(env, device, size);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (sectors <= 0 || sector_size != 512) return -EINVAL;
    java_block_context ctx = {env, device, flush};
    ventoy_android_block_io io = {
        .context = &ctx,
        .sector_count = (uint64_t)sectors,
        .sector_size = (uint32_t)sector_size,
        .flush = java_flush
    };
    /* Do not reject cancellation: completed writes may need flushing. */
    return ventoy_android_flush(&io);
}

/* Java contract: inspectNative(device, String[1], long[7]) returns errno.
 * Metadata order: style, data start/count, EFI start/count, reserved tail,
 * Secure Boot status. Outputs are valid only on success. */
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_inspectNative(
        JNIEnv *env, jclass clazz, jobject device,
        jobjectArray version_out, jlongArray metadata_out) {
    (void)clazz;
    if (!device || !version_out || !metadata_out ||
        (*env)->GetArrayLength(env, version_out) != 1 ||
        (*env)->GetArrayLength(env, metadata_out) != 7)
        return -EINVAL;
    jclass type = (*env)->GetObjectClass(env, device);
    if (!type) return -EIO;
    jmethodID blocks = (*env)->GetMethodID(env, type, "getBlockCount", "()J");
    if (!blocks) return -EIO;
    jmethodID size = (*env)->GetMethodID(env, type, "getBlockSize", "()I");
    if (!size) return -EIO;
    jmethodID read = (*env)->GetMethodID(env, type, "readBlocks", "(JI[BI)V");
    if (!read) return -EIO;
    (*env)->DeleteLocalRef(env, type);
    jlong sectors = (*env)->CallLongMethod(env, device, blocks);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    jint sector_size = (*env)->CallIntMethod(env, device, size);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (sectors <= 0 || sector_size != 512) return -EINVAL;
    java_block_context ctx = {env, device, read};
    ventoy_android_block_io io = {
        .context = &ctx,
        .sector_count = (uint64_t)sectors,
        .sector_size = (uint32_t)sector_size,
        .read = java_read
    };
    ventoy_android_installation_info info;
    int rc = ventoy_android_inspect_installation(&io, &info);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (rc) return rc;
    jlong metadata[7] = {
        (jlong)info.layout.style,
        (jlong)info.layout.data_start,
        (jlong)info.layout.data_sectors,
        (jlong)info.layout.efi_start,
        (jlong)info.layout.efi_sectors,
        (jlong)info.layout.reserved_tail_sectors,
        (jlong)info.secure_boot
    };
    jstring version = (*env)->NewStringUTF(env, info.version);
    if (!version) return -ENOMEM;
    (*env)->SetLongArrayRegion(env, metadata_out, 0, 7, metadata);
    if (!(*env)->ExceptionCheck(env))
        (*env)->SetObjectArrayElement(env, version_out, 0, version);
    (*env)->DeleteLocalRef(env, version);
    return (*env)->ExceptionCheck(env) ? -EIO : 0;
}
