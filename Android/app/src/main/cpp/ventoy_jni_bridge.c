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

#include "ventoy_install.h"
#include <stdlib.h>
#include <string.h>

typedef struct {
    java_block_context base;
    jmethodID write,flush,cancel,progress;
    jobject listener;
    jthrowable failure;
} install_context;

/* Capture the first Java exception so native failure reporting and cleanup
 * can finish without calling JNI with an exception pending. */
static int capture_failure(install_context *c,int rc) {
    JNIEnv *env=c->base.env;
    if ((*env)->ExceptionCheck(env)) {
        jthrowable t=(*env)->ExceptionOccurred(env);
        (*env)->ExceptionClear(env);
        if (!c->failure) c->failure=t;
        else (*env)->DeleteLocalRef(env,t);
        return -EIO;
    }
    return rc;
}
static int install_read(void *opaque,uint64_t lba,uint32_t count,void *buf) {
    install_context *c=opaque;
    if (c->failure) return -EIO;
    return capture_failure(c,java_read(&c->base,lba,count,buf));
}
static int install_write(void *opaque,uint64_t lba,uint32_t count,const void *buf) {
    install_context *c=opaque;
    if (c->failure) return -EIO;
    java_block_context w=c->base;w.read=c->write;
    return capture_failure(c,java_write(&w,lba,count,buf));
}
static int install_flush(void *opaque) {
    install_context *c=opaque;
    java_block_context f=c->base;f.read=c->flush;
    return capture_failure(c,java_flush(&f));
}
static int install_cancelled(void *opaque) {
    install_context *c=opaque;
    if (c->failure) return 1;
    if (!c->listener) return 0;
    JNIEnv *env=c->base.env;
    jboolean stop=(*env)->CallBooleanMethod(env,c->listener,c->cancel);
    return capture_failure(c,0)!=0 || stop;
}
static void install_progress(void *opaque,ventoy_android_install_stage stage) {
    install_context *c=opaque;
    if (!c->listener || c->failure) return;
    JNIEnv *env=c->base.env;
    (*env)->CallVoidMethod(env,c->listener,c->progress,(jint)stage);
    (void)capture_failure(c,0);
}
static int init_install_io(JNIEnv *env,jobject device,jobject listener,
    install_context *c,ventoy_android_block_io *io) {
    if (!device) return -EINVAL;
    c->base.env=env;c->base.device=device;c->listener=listener;
    jclass type=(*env)->GetObjectClass(env,device);
    if (!type) return -EIO;
#define GET_METHOD(dst,name,sig) do { dst=(*env)->GetMethodID(env,type,name,sig); if (!dst) {(*env)->DeleteLocalRef(env,type);return -EIO;} } while(0)
    jmethodID blocks,size;
    GET_METHOD(blocks,"getBlockCount","()J");
    GET_METHOD(size,"getBlockSize","()I");
    GET_METHOD(c->base.read,"readBlocks","(JI[BI)V");
    GET_METHOD(c->write,"writeBlocksVerified","(JI[BI)V");
    GET_METHOD(c->flush,"flushCache","()V");
    (*env)->DeleteLocalRef(env,type);
    if (listener) {
        type=(*env)->GetObjectClass(env,listener);
        if (!type) return -EIO;
        GET_METHOD(c->cancel,"isCancelled","()Z");
        GET_METHOD(c->progress,"onProgress","(I)V");
        (*env)->DeleteLocalRef(env,type);
    }
#undef GET_METHOD
    jlong n=(*env)->CallLongMethod(env,device,blocks);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    jint s=(*env)->CallIntMethod(env,device,size);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (n<=0 || s!=512) return -EINVAL;
    *io=(ventoy_android_block_io){.context=c,.sector_count=(uint64_t)n,.sector_size=512,
        .read=install_read,.write=install_write,.flush=install_flush,.cancelled=install_cancelled};
    return 0;
}
typedef struct {
    ventoy_android_install_options options;
    uint8_t *mbr,*core,*efi;
} install_assets;
static int copy_asset(JNIEnv *env,jbyteArray array,size_t min,size_t max,uint8_t **out,size_t *len) {
    if (!array) return -EINVAL;
    jsize n=(*env)->GetArrayLength(env,array);
    if ((size_t)n<min || (size_t)n>max) return -EINVAL;
    *out=malloc((size_t)n);
    if (!*out) return -ENOMEM;
    (*env)->GetByteArrayRegion(env,array,0,n,(jbyte *)*out);
    *len=(size_t)n;
    return (*env)->ExceptionCheck(env)?-EIO:0;
}
static int decode_install(JNIEnv *env,jlongArray config,jcharArray label,
    jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,jbyteArray guids,
    install_assets *a) {
    /* config: style, reserved sectors, ESP flag, sectors/cluster,
     * volume serial (unsigned 32-bit), core start LBA, Secure Boot flag. */
    if (!config || !label || !digest || !guids ||
        (*env)->GetArrayLength(env,config)!=7 ||
        (*env)->GetArrayLength(env,digest)!=32 ||
        (*env)->GetArrayLength(env,guids)!=48) return -EINVAL;
    jlong v[7];
    (*env)->GetLongArrayRegion(env,config,0,7,v);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if ((v[0]!=1 && v[0]!=2) || v[1]<0 || (v[2]!=0 && v[2]!=1) ||
        v[3]<0 || v[3]>UINT32_MAX || v[4]<0 || v[4]>UINT32_MAX ||
        v[5]<0 || (v[6]!=0 && v[6]!=1)) return -EINVAL;
    jsize n=(*env)->GetArrayLength(env,label);
    if (n>VENTOY_ANDROID_EXFAT_LABEL_MAX) return -EINVAL;
    ventoy_android_install_options *o=&a->options;
    o->partition.style=(ventoy_android_partition_style)v[0];
    o->partition.reserved_tail_sectors=(uint64_t)v[1];
    o->partition.efi_system_type=v[2]!=0;
    o->format.sectors_per_cluster=(uint32_t)v[3];
    o->format.volume_serial=(uint32_t)v[4];
    o->format.label_length=(size_t)n;
    (*env)->GetCharArrayRegion(env,label,0,n,(jchar *)o->format.label);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    o->boot.core_start_sector=(uint64_t)v[5];
    o->efi.secure_boot=(ventoy_android_efi_secure_boot)v[6];
    (*env)->GetByteArrayRegion(env,digest,0,32,(jbyte *)o->efi.expected_sha256);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    uint8_t ids[48];
    (*env)->GetByteArrayRegion(env,guids,0,48,(jbyte *)ids);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    memcpy(o->disk_guid,ids,16);memcpy(o->data_guid,ids+16,16);memcpy(o->efi_guid,ids+32,16);
    int rc=copy_asset(env,mbr,512,512,&a->mbr,&o->boot.mbr_template_size);
    if (rc) return rc;
    o->boot.mbr_template=a->mbr;
    rc=copy_asset(env,core,512,VENTOY_ANDROID_BOOT_MBR_CORE_SECTORS*VENTOY_ANDROID_BOOT_SECTOR_BYTES,&a->core,&o->boot.core_image_size);
    if (rc) return rc;
    o->boot.core_image=a->core;
    rc=copy_asset(env,efi,VENTOY_ANDROID_EFI_IMAGE_BYTES,VENTOY_ANDROID_EFI_IMAGE_BYTES,
                  &a->efi,&o->efi.image_size);
    o->efi.image=a->efi;
    return rc;
}
#define INSTALL_PLAN_FIELDS 19
static void encode_plan(const ventoy_android_install_plan *p,jlong v[INSTALL_PLAN_FIELDS]) {
    const ventoy_android_disk_layout *d=&p->partitions.layout;
    const ventoy_android_exfat_layout *f=&p->exfat;
    const jlong fields[INSTALL_PLAN_FIELDS]={
        (jlong)p->partitions.disk_sectors,d->style,p->partitions.efi_system_type,
        (jlong)d->data_start,(jlong)d->data_sectors,(jlong)d->efi_start,
        (jlong)d->efi_sectors,(jlong)d->reserved_tail_sectors,
        (jlong)f->partition_start,(jlong)f->partition_sectors,f->sectors_per_cluster,
        f->fat_offset,f->fat_sectors,f->cluster_heap_offset,f->cluster_count,
        f->bitmap_first_cluster,f->upcase_first_cluster,f->root_first_cluster,1};
    memcpy(v,fields,sizeof fields);
}
/* Internal JNI contract: preflight writes long[19]; install compares the
 * supplied plan to a fresh preflight. result int[3]: stage, errno, mutation
 * attempted. Java must retain the same exclusive device lease and assets. */
static jint installation_call(JNIEnv *env,jobject device,jobject listener,
    jlongArray config,jcharArray label,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jbyteArray guids,jlongArray plan_array,jintArray result_array,
    bool execute,bool authorized,jbyteArray uuid,jbyteArray plan_uuid) {
    bool identity=uuid || plan_uuid;
    if (execute && !authorized) return -EPERM;
    if (!plan_array || (*env)->GetArrayLength(env,plan_array)!=INSTALL_PLAN_FIELDS ||
        (execute && (!result_array || (*env)->GetArrayLength(env,result_array)!=3)))
        return -EINVAL;
    if (identity && (!uuid || !plan_uuid ||
        (*env)->GetArrayLength(env,uuid)!=VENTOY_ANDROID_BOOT_UUID_BYTES ||
        (*env)->GetArrayLength(env,plan_uuid)!=VENTOY_ANDROID_BOOT_UUID_BYTES)) return -EINVAL;
    install_context ctx={0};
    install_assets assets={0};
    ventoy_android_block_io io;
    ventoy_android_install_plan plan;
    ventoy_android_install_identity_options identified={0};
    ventoy_android_install_identity_plan bound={0};
    ventoy_android_install_result result={.stage=VENTOY_ANDROID_INSTALL_PREFLIGHT};
    int rc=init_install_io(env,device,listener,&ctx,&io);
    if (rc) goto cleanup;
    rc=decode_install(env,config,label,mbr,core,efi,digest,guids,&assets);
    if (rc) goto cleanup;
    if (identity) {
        identified.options=assets.options;
        identified.identity.policy=VENTOY_ANDROID_BOOT_UUID_INSTALL;
        (*env)->GetByteArrayRegion(env,uuid,0,VENTOY_ANDROID_BOOT_UUID_BYTES,(jbyte *)identified.identity.disk_uuid);
        if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
        rc=ventoy_android_preflight_install_with_identity(&io,&identified,&bound);
        if (!rc) plan=bound.layout;
    } else rc=ventoy_android_preflight_install(&io,&assets.options,&plan);
    if (rc) goto cleanup;
    jlong actual[INSTALL_PLAN_FIELDS];
    encode_plan(&plan,actual);
    if (!execute) {
        (*env)->SetLongArrayRegion(env,plan_array,0,INSTALL_PLAN_FIELDS,actual);
        if (identity && !(*env)->ExceptionCheck(env))
            (*env)->SetByteArrayRegion(env,plan_uuid,0,VENTOY_ANDROID_BOOT_UUID_BYTES,(const jbyte *)bound.disk_uuid);
        if ((*env)->ExceptionCheck(env)) rc=-EIO;
        goto cleanup;
    }
    jlong supplied[INSTALL_PLAN_FIELDS];
    (*env)->GetLongArrayRegion(env,plan_array,0,INSTALL_PLAN_FIELDS,supplied);
    if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
    if (memcmp(actual,supplied,sizeof actual)) {rc=-EINVAL;goto cleanup;}
    if (identity) {
        uint8_t supplied_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
        (*env)->GetByteArrayRegion(env,plan_uuid,0,sizeof supplied_uuid,(jbyte *)supplied_uuid);
        if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
        if (memcmp(supplied_uuid,bound.disk_uuid,sizeof supplied_uuid)) {rc=-EINVAL;goto cleanup;}
        rc=ventoy_android_install_with_identity(&io,&identified,&bound,true,install_progress,&ctx,&result);
    } else rc=ventoy_android_install(&io,&assets.options,&plan,true,install_progress,&ctx,&result);
cleanup:
    free(assets.mbr);free(assets.core);free(assets.efi);
    /* Capture initialization/decoding exceptions as well as I/O failures.
     * Publish the actual stage and mutation flag before rethrowing. */
    ctx.base.env=env;
    rc=capture_failure(&ctx,rc);
    if (ctx.failure && !rc) rc=-EIO;
    if (execute) {
        jint fields[3]={result.stage,rc,result.destructive_started};
        (*env)->SetIntArrayRegion(env,result_array,0,3,fields);
    }
    if (ctx.failure) {
        if (!(*env)->ExceptionCheck(env)) (*env)->Throw(env,ctx.failure);
        (*env)->DeleteLocalRef(env,ctx.failure);
    }
    return rc;
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_preflightInstallNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jlongArray config,
    jcharArray label,jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,
    jbyteArray guids,jlongArray plan) {
    (void)clazz;
    return installation_call(env,device,listener,config,label,mbr,core,efi,digest,guids,
                             plan,NULL,false,false,NULL,NULL);
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_installNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jlongArray config,
    jcharArray label,jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,
    jbyteArray guids,jlongArray plan,jboolean authorized,jintArray result) {
    (void)clazz;
    return installation_call(env,device,listener,config,label,mbr,core,efi,digest,guids,
                             plan,result,true,authorized==JNI_TRUE,NULL,NULL);
}

#include "ventoy_update.h"

typedef struct {
    ventoy_android_update_options options;
    uint8_t *mbr,*core,*efi;
} update_assets;

static int decode_update(JNIEnv *env,jstring version,jlong core_start,jint secure,
    jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,update_assets *a) {
    if (!version || core_start<0 || (secure!=0 && secure!=1) ||
        !digest || (*env)->GetArrayLength(env,digest)!=32) return -EINVAL;
    jsize n=(*env)->GetStringUTFLength(env,version);
    if (n<=0 || n>=VENTOY_ANDROID_VERSION_CAPACITY) return -EINVAL;
    const char *v=(*env)->GetStringUTFChars(env,version,NULL);
    if (!v) return -ENOMEM;
    memcpy(a->options.target_version,v,(size_t)n);
    a->options.target_version[n]=0;
    (*env)->ReleaseStringUTFChars(env,version,v);
    a->options.boot.core_start_sector=(uint64_t)core_start;
    a->options.efi.secure_boot=(ventoy_android_efi_secure_boot)secure;
    (*env)->GetByteArrayRegion(env,digest,0,32,(jbyte *)a->options.efi.expected_sha256);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    int rc=copy_asset(env,mbr,512,512,&a->mbr,&a->options.boot.mbr_template_size);
    if (rc) return rc;
    a->options.boot.mbr_template=a->mbr;
    rc=copy_asset(env,core,512,VENTOY_ANDROID_BOOT_MBR_CORE_SECTORS*VENTOY_ANDROID_BOOT_SECTOR_BYTES,&a->core,&a->options.boot.core_image_size);
    if (rc) return rc;
    a->options.boot.core_image=a->core;
    rc=copy_asset(env,efi,VENTOY_ANDROID_EFI_IMAGE_BYTES,VENTOY_ANDROID_EFI_IMAGE_BYTES,
                  &a->efi,&a->options.efi.image_size);
    a->options.efi.image=a->efi;
    return rc;
}
#define UPDATE_PLAN_FIELDS 12
static void encode_update_plan(const ventoy_android_update_plan *p,jlong v[UPDATE_PLAN_FIELDS]) {
    const ventoy_android_disk_layout *d=&p->partitions.layout;
    const jlong fields[UPDATE_PLAN_FIELDS]={
        (jlong)p->partitions.disk_sectors,d->style,p->partitions.efi_system_type,
        (jlong)d->data_start,(jlong)d->data_sectors,(jlong)d->efi_start,
        (jlong)d->efi_sectors,(jlong)d->reserved_tail_sectors,
        p->installed.secure_boot,p->target_secure_boot,1,0};
    memcpy(v,fields,sizeof fields);
}
static void update_progress(void *opaque,ventoy_android_update_stage stage) {
    install_context *c=opaque;
    if (!c->listener || c->failure) return;
    JNIEnv *env=c->base.env;
    (*env)->CallVoidMethod(env,c->listener,c->progress,(jint)stage);
    (void)capture_failure(c,0);
}
static int compare_java_version(JNIEnv *env,jobjectArray versions,jsize index,const char *expected) {
    jstring s=(jstring)(*env)->GetObjectArrayElement(env,versions,index);
    if ((*env)->ExceptionCheck(env)) return -EIO;
    if (!s) return -EINVAL;
    const char *v=(*env)->GetStringUTFChars(env,s,NULL);
    int rc=v?(strcmp(v,expected)?-EINVAL:0):-ENOMEM;
    if (v) (*env)->ReleaseStringUTFChars(env,s,v);
    (*env)->DeleteLocalRef(env,s);
    return rc;
}
/* Internal contract: long[12] geometry/configuration, String[2] installed
 * and target versions, byte[32] target digest. Preflight fills outputs;
 * execution compares them against a fresh plan. Caller must maintain
 * exclusive device access and immutable approved assets between calls.
 * result int[3]: stage, errno, mutation attempted. */
static jint update_call(JNIEnv *env,jobject device,jobject listener,jstring version,
    jlong core_start,jint secure,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jlongArray plan_array,jobjectArray versions,jbyteArray plan_digest,
    jintArray result_array,bool execute,bool authorized,jbyteArray plan_uuid) {
    if (execute && !authorized) return -EPERM;
    if (!plan_array || !versions || !plan_digest ||
        (*env)->GetArrayLength(env,plan_array)!=UPDATE_PLAN_FIELDS ||
        (*env)->GetArrayLength(env,versions)!=2 ||
        (*env)->GetArrayLength(env,plan_digest)!=32 ||
        (execute && (!result_array || (*env)->GetArrayLength(env,result_array)!=3)))
        return -EINVAL;
    if (plan_uuid && (*env)->GetArrayLength(env,plan_uuid)!=VENTOY_ANDROID_BOOT_UUID_BYTES) return -EINVAL;
    install_context ctx={0};
    update_assets assets={0};
    ventoy_android_block_io io;
    ventoy_android_update_plan plan;
    ventoy_android_update_identity_options identified={0};
    ventoy_android_update_identity_plan bound={0};
    ventoy_android_update_result result={.stage=VENTOY_ANDROID_UPDATE_PREFLIGHT};
    int rc=init_install_io(env,device,listener,&ctx,&io);
    if (rc) goto cleanup;
    rc=decode_update(env,version,core_start,secure,mbr,core,efi,digest,&assets);
    if (rc) goto cleanup;
    if (plan_uuid) {
        identified.options=assets.options;
        identified.identity.policy=VENTOY_ANDROID_BOOT_UUID_PRESERVE;
        rc=ventoy_android_preflight_update_with_identity(&io,&identified,&bound);
        if (!rc) plan=bound.update;
    } else rc=ventoy_android_preflight_update(&io,&assets.options,&plan);
    if (rc) goto cleanup;
    jlong actual[UPDATE_PLAN_FIELDS];
    encode_update_plan(&plan,actual);
    if (!execute) {
        jstring installed=(*env)->NewStringUTF(env,plan.installed.version);
        if (!installed) {rc=-ENOMEM;goto cleanup;}
        jstring target=(*env)->NewStringUTF(env,plan.target_version);
        if (!target) {(*env)->DeleteLocalRef(env,installed);rc=-ENOMEM;goto cleanup;}
        (*env)->SetLongArrayRegion(env,plan_array,0,UPDATE_PLAN_FIELDS,actual);
        if (!(*env)->ExceptionCheck(env))
            (*env)->SetObjectArrayElement(env,versions,0,installed);
        if (!(*env)->ExceptionCheck(env))
            (*env)->SetObjectArrayElement(env,versions,1,target);
        if (!(*env)->ExceptionCheck(env))
            (*env)->SetByteArrayRegion(env,plan_digest,0,32,(const jbyte *)plan.target_efi_sha256);
        if (plan_uuid && !(*env)->ExceptionCheck(env))
            (*env)->SetByteArrayRegion(env,plan_uuid,0,VENTOY_ANDROID_BOOT_UUID_BYTES,(const jbyte *)bound.disk_uuid);
        (*env)->DeleteLocalRef(env,installed);
        (*env)->DeleteLocalRef(env,target);
        if ((*env)->ExceptionCheck(env)) rc=-EIO;
        goto cleanup;
    }
    jlong supplied[UPDATE_PLAN_FIELDS];
    uint8_t supplied_digest[32];
    (*env)->GetLongArrayRegion(env,plan_array,0,UPDATE_PLAN_FIELDS,supplied);
    if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
    (*env)->GetByteArrayRegion(env,plan_digest,0,32,(jbyte *)supplied_digest);
    if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
    if (memcmp(actual,supplied,sizeof actual) ||
        memcmp(supplied_digest,plan.target_efi_sha256,32)) {rc=-EINVAL;goto cleanup;}
    rc=compare_java_version(env,versions,0,plan.installed.version);
    if (rc) goto cleanup;
    rc=compare_java_version(env,versions,1,plan.target_version);
    if (rc) goto cleanup;
    if (plan_uuid) {
        uint8_t supplied_uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
        (*env)->GetByteArrayRegion(env,plan_uuid,0,sizeof supplied_uuid,(jbyte *)supplied_uuid);
        if ((*env)->ExceptionCheck(env)) {rc=-EIO;goto cleanup;}
        if (memcmp(supplied_uuid,bound.disk_uuid,sizeof supplied_uuid)) {rc=-EINVAL;goto cleanup;}
        rc=ventoy_android_update_with_identity(&io,&identified,&bound,true,update_progress,&ctx,&result);
    } else rc=ventoy_android_update(&io,&assets.options,&plan,true,update_progress,&ctx,&result);
cleanup:
    free(assets.mbr);free(assets.core);free(assets.efi);
    /* Capture initialization/decoding exceptions as well as I/O failures.
     * Publish the actual stage and mutation flag before rethrowing. */
    ctx.base.env=env;
    rc=capture_failure(&ctx,rc);
    if (ctx.failure && !rc) rc=-EIO;
    if (execute) {
        jint fields[3]={result.stage,rc,result.destructive_started};
        (*env)->SetIntArrayRegion(env,result_array,0,3,fields);
    }
    if (ctx.failure) {
        if (!(*env)->ExceptionCheck(env)) (*env)->Throw(env,ctx.failure);
        (*env)->DeleteLocalRef(env,ctx.failure);
    }
    return rc;
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_preflightUpdateNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jstring version,
    jlong core_start,jint secure,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jlongArray plan,jobjectArray versions,jbyteArray plan_digest) {
    (void)clazz;
    return update_call(env,device,listener,version,core_start,secure,mbr,core,efi,digest,
                       plan,versions,plan_digest,NULL,false,false,NULL);
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_updateNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jstring version,
    jlong core_start,jint secure,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jlongArray plan,jobjectArray versions,jbyteArray plan_digest,
    jboolean authorized,jintArray result) {
    (void)clazz;
    return update_call(env,device,listener,version,core_start,secure,mbr,core,efi,digest,
                       plan,versions,plan_digest,result,true,authorized==JNI_TRUE,NULL);
}

/* Identity-aware entry points retain legacy geometry arrays and carry the
 * approved raw UUID separately. Outputs are valid only on success. */
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_preflightInstallWithIdentityNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jlongArray config,
    jcharArray label,jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,
    jbyteArray guids,jlongArray plan,jbyteArray uuid,jbyteArray plan_uuid) {
    (void)clazz;
    if (!uuid || !plan_uuid || (*env)->IsSameObject(env,uuid,plan_uuid)) return -EINVAL;
    return installation_call(env,device,listener,config,label,mbr,core,efi,digest,guids,
        plan,NULL,false,false,uuid,plan_uuid);
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_installWithIdentityNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jlongArray config,
    jcharArray label,jbyteArray mbr,jbyteArray core,jbyteArray efi,jbyteArray digest,
    jbyteArray guids,jlongArray plan,jbyteArray uuid,jbyteArray plan_uuid,
    jboolean authorized,jintArray result) {
    (void)clazz;
    if (authorized!=JNI_TRUE) return -EPERM;
    if (!uuid || !plan_uuid || (*env)->IsSameObject(env,uuid,plan_uuid)) return -EINVAL;
    return installation_call(env,device,listener,config,label,mbr,core,efi,digest,guids,
        plan,result,true,true,uuid,plan_uuid);
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_preflightUpdateWithIdentityNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jstring version,
    jlong core_start,jint secure,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jlongArray plan,jobjectArray versions,jbyteArray plan_digest,
    jbyteArray plan_uuid) {
    (void)clazz;
    if (!plan_uuid) return -EINVAL;
    return update_call(env,device,listener,version,core_start,secure,mbr,core,efi,digest,
        plan,versions,plan_digest,NULL,false,false,plan_uuid);
}
JNIEXPORT jint JNICALL
Java_com_sumon_ventoy_NativeVentoyBridge_updateWithIdentityNative(
    JNIEnv *env,jclass clazz,jobject device,jobject listener,jstring version,
    jlong core_start,jint secure,jbyteArray mbr,jbyteArray core,jbyteArray efi,
    jbyteArray digest,jlongArray plan,jobjectArray versions,jbyteArray plan_digest,
    jbyteArray plan_uuid,jboolean authorized,jintArray result) {
    (void)clazz;
    if (authorized!=JNI_TRUE) return -EPERM;
    if (!plan_uuid) return -EINVAL;
    return update_call(env,device,listener,version,core_start,secure,mbr,core,efi,digest,
        plan,versions,plan_digest,result,true,true,plan_uuid);
}
