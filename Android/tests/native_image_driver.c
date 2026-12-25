/* SPDX-License-Identifier: GPL-3.0-or-later
 * Host-only integration adapter: creates disposable regular image files.
 * Never use on a physical device. Authentication occurs in the Python runner.
 */
#define _POSIX_C_SOURCE 200809L
#define _FILE_OFFSET_BITS 64
#include "ventoy_install.h"
#include "ventoy_update.h"
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define SECTORS UINT64_C(524288)
#define SECTOR 512u
typedef struct { int fd; unsigned writes; bool cancelled; } disk_context;

static int transfer(int fd,uint64_t offset,void *data,size_t size,bool write) {
    unsigned char *p=data;
    while(size) {
        ssize_t n=write?pwrite(fd,p,size,(off_t)offset):pread(fd,p,size,(off_t)offset);
        if(n<0) { if(errno==EINTR) continue; return -errno; }
        if(!n) return -EIO;
        p+=n;size-=(size_t)n;offset+=(uint64_t)n;
    }
    return 0;
}
static bool valid_range(uint64_t lba,uint32_t n) {
    return n && lba<SECTORS && n<=SECTORS-lba && n<=32;
}
static int read_disk(void *context,uint64_t lba,uint32_t n,void *buffer) {
    disk_context *d=context;
    if(!valid_range(lba,n)) return -ERANGE;
    return transfer(d->fd,lba*SECTOR,buffer,(size_t)n*SECTOR,false);
}
static int write_disk(void *context,uint64_t lba,uint32_t n,const void *buffer) {
    disk_context *d=context;
    if(!valid_range(lba,n)) return -ERANGE;
    ++d->writes;
    return transfer(d->fd,lba*SECTOR,(void *)buffer,(size_t)n*SECTOR,true);
}
static int flush_disk(void *context) {
    return fsync(((disk_context *)context)->fd)?-errno:0;
}
static int cancelled(void *context) {return ((disk_context *)context)->cancelled;}
static void fail(const char *msg,int rc) {
    fprintf(stderr,"%s: %d\n",msg,rc);
    exit(EXIT_FAILURE);
}
#define CHECK(condition, message) do { if(!(condition)) fail(message,-EINVAL); } while(0)
#define CALL(fn) do { int status=(fn); if(status) fail(#fn,status); } while(0)

static unsigned char *load(const char *path,size_t max,size_t *length) {
    int fd=open(path,O_RDONLY|O_NOFOLLOW);
    if(fd<0) fail("open input",-errno);
    struct stat st;
    CHECK(!fstat(fd,&st) && S_ISREG(st.st_mode) && st.st_size>0 &&
          (uint64_t)st.st_size<=max,"asset type or size");
    *length=(size_t)st.st_size;
    unsigned char *bytes=malloc(*length);
    CHECK(bytes,"allocate asset");
    CALL(transfer(fd,0,bytes,*length,false));
    CHECK(!close(fd),"close asset");
    return bytes;
}
static void digest_hex(const char *s,uint8_t *out) {
    CHECK(strlen(s)==64,"digest length");
    for(unsigned i=0;i<32;++i) {
        char a=s[2*i],b=s[2*i+1];
        CHECK(strchr("0123456789abcdef",a) && strchr("0123456789abcdef",b),"digest encoding");
        char pair[]={a,b,0};
        out[i]=(uint8_t)strtoul(pair,NULL,16);
    }
}
static int new_image(const char *path) {
    int fd=open(path,O_RDWR|O_CREAT|O_EXCL|O_NOFOLLOW,0600);
    if(fd<0) fail("create exclusive image",-errno);
    struct stat st;
    CHECK(!fstat(fd,&st) && S_ISREG(st.st_mode),"not a regular file");
    CHECK(!ftruncate(fd,(off_t)(SECTORS*SECTOR)),"allocate sparse image");
    return fd;
}
/* Preserve independent before/after snapshots without creating real devices. */
static void snapshot(int fd,const char *path) {
    static uint8_t chunk[65536],zero[65536];
    int out=new_image(path);
    for(uint64_t offset=0;offset<SECTORS*SECTOR;offset+=sizeof chunk) {
        CALL(transfer(fd,offset,chunk,sizeof chunk,false));
        if(memcmp(chunk,zero,sizeof chunk))
            CALL(transfer(out,offset,chunk,sizeof chunk,true));
    }
    CHECK(!fsync(out) && !close(out),"flush snapshot");
}
int main(int argc,char **argv) {
    /* working/reinstalled image, before snapshot, scheme, version, boot, core,
     * plain, sha, secure, sha, after-update snapshot */
    CHECK(argc==12,"usage: driver REINSTALLED BEFORE mbr|gpt VERSION BOOT CORE PLAIN PLAIN_SHA SECURE SECURE_SHA UPDATED");
    CHECK(!strcmp(argv[3],"mbr") || !strcmp(argv[3],"gpt"),"scheme");
    bool gpt=!strcmp(argv[3],"gpt");
    size_t boot_size,core_size,plain_size,secure_size;
    uint8_t *boot=load(argv[5],512,&boot_size),*core=load(argv[6],2047*512,&core_size);
    uint8_t *plain=load(argv[7],VENTOY_ANDROID_EFI_IMAGE_BYTES,&plain_size);
    uint8_t *secure=load(argv[9],VENTOY_ANDROID_EFI_IMAGE_BYTES,&secure_size);
    disk_context dev={.fd=new_image(argv[1])};
    ventoy_android_block_io io={.context=&dev,.sector_count=SECTORS,.sector_size=SECTOR,
        .read=read_disk,.write=write_disk,.flush=flush_disk,.cancelled=cancelled};
    /* The adapter itself rejects out-of-range operations, even without engine validation. */
    uint8_t sentinel[512]; memset(sentinel,0xa5,sizeof sentinel);
    CHECK(read_disk(&dev,SECTORS,1,sentinel)==-ERANGE &&
          write_disk(&dev,SECTORS-1,2,sentinel)==-ERANGE && !dev.writes,"adapter bounds");
    ventoy_android_install_identity_options install={.options={
        .partition={.style=gpt?VENTOY_ANDROID_GPT:VENTOY_ANDROID_MBR,
                    .reserved_tail_sectors=4096,.efi_system_type=true},
        .format={.label={'V','e','n','t','o','y'},.label_length=6,.volume_serial=12345},
        .boot={.mbr_template=boot,.mbr_template_size=boot_size,.core_image=core,
               .core_image_size=core_size,.core_start_sector=gpt?34:1},
        .efi={.image=plain,.image_size=plain_size,.secure_boot=VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED},
        .disk_guid={1},.data_guid={2},.efi_guid={3}},
        .identity={.policy=VENTOY_ANDROID_BOOT_UUID_INSTALL,.disk_uuid={4}}};
    digest_hex(argv[8],install.options.efi.expected_sha256);
    ventoy_android_install_identity_plan plan;
    ventoy_android_install_result install_result;
    CALL(ventoy_android_preflight_install_with_identity(&io,&install,&plan));
    CHECK(!dev.writes,"read-only install preflight");
    CHECK(ventoy_android_install_with_identity(&io,&install,&plan,false,NULL,NULL,&install_result)==-EPERM &&
          !dev.writes && !install_result.destructive_started,"unauthorized install");
    dev.cancelled=true;
    CHECK(ventoy_android_install_with_identity(&io,&install,&plan,true,NULL,NULL,&install_result)==-ECANCELED &&
          !dev.writes && !install_result.destructive_started,"cancelled install");
    dev.cancelled=false;
    CALL(ventoy_android_install_with_identity(&io,&install,&plan,true,NULL,NULL,&install_result));
    CHECK(install_result.stage==VENTOY_ANDROID_INSTALL_COMPLETE && install_result.destructive_started,
          "installation completion");
    CALL(ventoy_android_verify_installation_with_identity(&io,&install,&plan));
    ventoy_android_installation_info info;
    CALL(ventoy_android_inspect_installation(&io,&info));
    CHECK(!strcmp(info.version,argv[4]) && info.secure_boot==VENTOY_ANDROID_SECURE_BOOT_DISABLED,
          "fresh installation inspection");
    /* Add nonzero sentinels only to otherwise unallocated data and the reserved tail. */
    uint64_t efi=plan.layout.partitions.layout.efi_start;
    CALL(write_disk(&dev,efi-1,1,sentinel));
    CALL(write_disk(&dev,efi+65536,1,sentinel));
    for(uint64_t lba=2040;lba<2048;++lba) CALL(write_disk(&dev,lba,1,sentinel));
    CALL(flush_disk(&dev));
    snapshot(dev.fd,argv[2]);
    ventoy_android_update_identity_options update={.options={
        .boot=install.options.boot,
        .efi={.image=secure,.image_size=secure_size,.secure_boot=VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED}},
        .identity={.policy=VENTOY_ANDROID_BOOT_UUID_PRESERVE}};
    CHECK(strlen(argv[4])<sizeof update.options.target_version,"version length");
    strcpy(update.options.target_version,argv[4]);
    digest_hex(argv[10],update.options.efi.expected_sha256);
    ventoy_android_update_identity_plan update_plan;
    unsigned writes=dev.writes;
    CALL(ventoy_android_preflight_update_with_identity(&io,&update,&update_plan));
    CHECK(dev.writes==writes,"read-only update preflight");
    ventoy_android_update_result update_result;
    ventoy_android_update_identity_plan stale=update_plan;stale.disk_uuid[0]^=1;
    CHECK(ventoy_android_update_with_identity(&io,&update,&stale,true,NULL,NULL,&update_result)!=0 &&
          dev.writes==writes && !update_result.destructive_started,"stale update plan");
    CHECK(ventoy_android_update_with_identity(&io,&update,&update_plan,false,NULL,NULL,&update_result)==-EPERM &&
          dev.writes==writes && !update_result.destructive_started,"unauthorized update");
    CALL(ventoy_android_update_with_identity(&io,&update,&update_plan,true,NULL,NULL,&update_result));
    CHECK(update_result.stage==VENTOY_ANDROID_UPDATE_COMPLETE && update_result.destructive_started,
          "update completion");
    CALL(ventoy_android_verify_update_with_identity(&io,&update,&update_plan));
    CALL(ventoy_android_inspect_installation(&io,&info));
    CHECK(!strcmp(info.version,argv[4]) && info.secure_boot==VENTOY_ANDROID_SECURE_BOOT_ENABLED,
          "updated installation inspection");
    CALL(flush_disk(&dev));
    snapshot(dev.fd,argv[11]);
    /* Reinstall on the same disposable image requires fresh authorization
     * and a distinct test UUID/GUIDs. No existing update plan is reused. */
    install.identity.disk_uuid[0]=5;
    install.options.disk_guid[0]=6;
    install.options.data_guid[0]=7;
    install.options.efi_guid[0]=8;
    writes=dev.writes;
    CALL(ventoy_android_preflight_install_with_identity(&io,&install,&plan));
    CHECK(dev.writes==writes,"read-only reinstall preflight");
    CALL(ventoy_android_install_with_identity(&io,&install,&plan,true,NULL,NULL,&install_result));
    CHECK(install_result.stage==VENTOY_ANDROID_INSTALL_COMPLETE,"reinstallation completion");
    CALL(ventoy_android_verify_installation_with_identity(&io,&install,&plan));
    CALL(ventoy_android_inspect_installation(&io,&info));
    CHECK(!strcmp(info.version,argv[4]) && info.secure_boot==VENTOY_ANDROID_SECURE_BOOT_DISABLED,
          "reinstalled inspection");
    CALL(flush_disk(&dev));
    CHECK(!close(dev.fd),"close image");
    free(boot);free(core);free(plain);free(secure);
    puts("File-backed install/update/reinstall succeeded; independent image inspection follows.");
    return 0;
}
