/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_install.h"
#include <assert.h>
#include <errno.h>
#include <string.h>
#define DISK_SECTORS 131072u
static uint8_t disk[DISK_SECTORS][512], image[VENTOY_ANDROID_EFI_IMAGE_BYTES];
static uint8_t mbr[512], core[33*512];
static ventoy_android_efi_assets assets;
static ventoy_android_install_options options;
static ventoy_android_install_plan plan;
static ventoy_android_install_result result;
static unsigned reads,writes,flushes,fail_read,fail_write,fail_flush,stages;
static bool stop;
static int cancel_stage;
static int rd(void *ctx,uint64_t lba,uint32_t count,void *buf) {
    (void)ctx;
    assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba);
    if (++reads==fail_read) return -EIO;
    memcpy(buf,disk+lba,(size_t)count*512);return 0;
}
static int wr(void *ctx,uint64_t lba,uint32_t count,const void *buf) {
    (void)ctx;
    assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba && count<=32);
    uint64_t tail=plan.partitions.layout.efi_start+65536;
    uint64_t end=DISK_SECTORS-(options.partition.style==VENTOY_ANDROID_GPT?33:0);
    assert(lba+count<=tail || lba>=end);
    if (++writes==fail_write) return -EIO;
    memcpy(disk+lba,buf,(size_t)count*512);return 0;
}
static int flush(void *ctx) {(void)ctx;return ++flushes==fail_flush?-EIO:0;}
static int cancelled(void *ctx) {(void)ctx;return stop;}
static ventoy_android_block_io io={.sector_count=DISK_SECTORS,.sector_size=512,
    .read=rd,.write=wr,.flush=flush,.cancelled=cancelled};
static void put16(uint8_t *p,uint32_t v) {
    p[0]=(uint8_t)v;p[1]=(uint8_t)(v>>8);
}
static void put32(uint8_t *p,uint32_t v) {
    put16(p,v);put16(p+2,v>>16);
}
static uint8_t *cluster(unsigned c) {
    return image+(97+(c-2)*4)*512;
}
static void entry(uint8_t *p,const char *name,uint8_t attr,unsigned c,unsigned size) {
    memcpy(p,name,11);p[11]=attr;put16(p+26,c);put32(p+28,size);
}
static void make_image(void) {
    memset(image,0,sizeof image);
    image[0]=0xeb;image[1]=0x3c;image[2]=0x90;
    memcpy(image+3,"MSDOS5.0",8);
    put16(image+11,512);image[13]=4;put16(image+14,1);
    image[16]=1;put16(image+17,512);image[21]=248;
    put16(image+22,64);put16(image+24,32);put16(image+26,64);
    put32(image+32,65536);image[510]=0x55;image[511]=0xaa;
    put16(image+512,0xfff8);
    for(unsigned i=1;i<8;++i) put16(image+512+i*2,0xffff);
    entry(image+65*512,"EFI        ",16,2,0);
    entry(image+65*512+32,"GRUB       ",16,3,0);
    entry(cluster(2),"BOOT       ",16,4,0);
    entry(cluster(3),"GRUB    CFG",32,5,1);
    entry(cluster(4),"BOOTX64 EFI",32,6,2);
    cluster(5)[0]='A';memcpy(cluster(6),"MZ",2);
    /* Independent Python hashlib SHA-256 of the exact synthetic image. */
    assets=(ventoy_android_efi_assets){
        .image=image,.image_size=sizeof image,
        .expected_sha256={0x92,0x7f,0xd6,0x4b,0x6b,0xce,0x2f,0x7a,
          0x9c,0x87,0x5c,0x2d,0x99,0x76,0x7a,0x9f,
          0x8f,0x62,0xb8,0x8a,0xb5,0x39,0xdc,0x98,
          0x4d,0x37,0xc7,0xa4,0x6b,0x5c,0x19,0xc2},
        .secure_boot=VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED
    };
}

static void progress(void *ctx,ventoy_android_install_stage stage) {
    (void)ctx;
    assert((unsigned)stage==stages++);
    if ((int)stage==cancel_stage) stop=true;
}
static void setup(ventoy_android_partition_style style) {
    memset(disk,0,sizeof disk);
    memset(mbr,0x42,sizeof mbr);mbr[510]=0x55;mbr[511]=0xaa;
    memset(core,0x37,sizeof core);
    make_image();
    options=(ventoy_android_install_options){
        .partition={.style=style,.reserved_tail_sectors=2048,.efi_system_type=true},
        .format={.volume_serial=123},
        .boot={.mbr_template=mbr,.mbr_template_size=sizeof mbr,
            .core_image=core,.core_image_size=sizeof core,.core_start_sector=34},
        .efi=assets,.disk_guid={1},.data_guid={2},.efi_guid={3}
    };
    reads=writes=flushes=fail_read=fail_write=fail_flush=stages=0;
    stop=false;cancel_stage=-1;
    assert(!ventoy_android_preflight_install(&io,&options,&plan));
    assert(!writes && !flushes);
}
static int run(bool auth) {
    return ventoy_android_install(&io,&options,&plan,auth,progress,NULL,&result);
}
static void success(ventoy_android_partition_style style) {
    setup(style);
    uint64_t tail=plan.partitions.layout.efi_start+65536;
    uint64_t end=DISK_SECTORS-(style==VENTOY_ANDROID_GPT?33:0);
    memset(disk+tail,0xa5,(size_t)(end-tail)*512);
    assert(!run(true));
    assert(result.status==0 && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_COMPLETE && stages==7);
    for(uint64_t i=tail;i<end;++i)
        for(unsigned j=0;j<512;++j) assert(disk[i][j]==0xa5);
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    unsigned w=writes,f=flushes;
    assert(!ventoy_android_verify_installation(&ro,&options,&plan));
    const uint64_t corruptions[]={0,34,plan.partitions.layout.data_start,
        plan.partitions.layout.efi_start+65535};
    for(unsigned i=0;i<sizeof corruptions/sizeof corruptions[0];++i) {
        disk[corruptions[i]][0]^=1;
        assert(ventoy_android_verify_installation(&ro,&options,&plan)!=0);
        disk[corruptions[i]][0]^=1;
    }
    assert(!ventoy_android_verify_installation(&ro,&options,&plan));
    assert(writes==w && flushes==f);
}
static void failures(void) {
    setup(VENTOY_ANDROID_GPT);
    unsigned r=reads;
    assert(run(false)==-EPERM && reads==r && !writes && !stages);
    assert(!result.destructive_started);
    plan.exfat.fat_offset++;
    assert(run(true)==-EINVAL && !writes && !result.destructive_started);
    setup(VENTOY_ANDROID_GPT);
    memcpy(options.data_guid,options.disk_guid,16);
    assert(ventoy_android_preflight_install(&io,&options,&plan)==-EINVAL);
    memset(options.data_guid,0,16);
    assert(ventoy_android_preflight_install(&io,&options,&plan)==-EINVAL);
    assert(!writes);
    setup(VENTOY_ANDROID_MBR);stop=true;
    assert(run(true)==-ECANCELED && !writes && !result.destructive_started);
    setup(VENTOY_ANDROID_MBR);cancel_stage=VENTOY_ANDROID_INSTALL_FORMAT;
    assert(run(true)==-ECANCELED && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_FORMAT && stages==3);
    setup(VENTOY_ANDROID_MBR);fail_read=reads+1;
    assert(run(true)==-EIO && !writes && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_PARTITIONS);
    setup(VENTOY_ANDROID_GPT);fail_write=1;
    assert(run(true)==-EIO && result.destructive_started && stages==2);
    setup(VENTOY_ANDROID_GPT);fail_flush=1;
    assert(run(true)==-EIO && result.destructive_started && stages==2);
    assert(result.stage==VENTOY_ANDROID_INSTALL_PARTITIONS);
}
static uint8_t full_core[2047*512];
static ventoy_android_install_identity_options identified;
static ventoy_android_install_identity_plan bound;

static void identity_setup(ventoy_android_partition_style style) {
    setup(style);
    identified=(ventoy_android_install_identity_options){.options=options,
        .identity={.policy=VENTOY_ANDROID_BOOT_UUID_INSTALL,.disk_uuid={0x82,0x17}}};
    memset(full_core,0x37,sizeof full_core);
    memset(mbr+384,0,16);
    identified.options.boot.core_start_sector=style==VENTOY_ANDROID_GPT?34:1;
    identified.options.boot.core_image=full_core;
    identified.options.boot.core_image_size=
        (2048-identified.options.boot.core_start_sector)*512;
    if(style==VENTOY_ANDROID_GPT) {
        mbr[92]=0x22;
        full_core[500]=0x23;
    }
    assert(!ventoy_android_preflight_install_with_identity(&io,&identified,&bound));
    assert(!writes && !flushes);
    assert(!memcmp(bound.disk_uuid,identified.identity.disk_uuid,16));
    plan=bound.layout;
}
static int identity_run(bool auth) {
    return ventoy_android_install_with_identity(&io,&identified,&bound,auth,
                                                progress,NULL,&result);
}
static void identity_success(ventoy_android_partition_style style) {
    identity_setup(style);
    uint64_t tail=plan.partitions.layout.efi_start+65536;
    uint64_t end=DISK_SECTORS-(style==VENTOY_ANDROID_GPT?33:0);
    memset(disk+tail,0xa5,(size_t)(end-tail)*512);
    assert(!identity_run(true));
    assert(result.status==0 && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_COMPLETE && stages==7);
    uint8_t expected[440];
    memcpy(expected,mbr,sizeof expected);
    memcpy(expected+384,bound.disk_uuid,16);
    assert(!memcmp(disk[0],expected,sizeof expected));
    assert(!memcmp(disk+identified.options.boot.core_start_sector,full_core,
                   identified.options.boot.core_image_size));
    for(uint64_t i=tail;i<end;++i)
        for(unsigned j=0;j<512;++j) assert(disk[i][j]==0xa5);
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    unsigned w=writes,f=flushes;
    assert(!ventoy_android_verify_installation_with_identity(&ro,&identified,&bound));
    const uint64_t sectors[]={0,0,identified.options.boot.core_start_sector,2047,
        plan.partitions.layout.data_start,plan.partitions.layout.efi_start+65535};
    const unsigned offsets[]={384,0,0,511,0,0};
    for(unsigned i=0;i<sizeof sectors/sizeof sectors[0];++i) {
        disk[sectors[i]][offsets[i]]^=1;
        assert(ventoy_android_verify_installation_with_identity(&ro,&identified,&bound)!=0);
        disk[sectors[i]][offsets[i]]^=1;
    }
    assert(!ventoy_android_verify_installation_with_identity(&ro,&identified,&bound));
    assert(writes==w && flushes==f);
}
static void identity_failures(void) {
    identity_setup(VENTOY_ANDROID_GPT);
    unsigned r=reads;
    assert(identity_run(false)==-EPERM && reads==r && !writes && !stages);
    assert(!result.destructive_started);
    bound.disk_uuid[0]^=1;
    assert(identity_run(true)==-EINVAL && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_GPT);
    bound.layout.exfat.fat_offset++;
    assert(identity_run(true)==-EINVAL && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_MBR);
    memset(identified.identity.disk_uuid,0,16);
    assert(ventoy_android_preflight_install_with_identity(&io,&identified,&bound)!=0);
    const uint8_t zero[16]={0};
    assert(!memcmp(bound.disk_uuid,zero,16) && !writes && !flushes);
    identity_setup(VENTOY_ANDROID_MBR);
    stop=true;
    assert(identity_run(true)==-ECANCELED && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_MBR);
    cancel_stage=VENTOY_ANDROID_INSTALL_FORMAT;
    assert(identity_run(true)==-ECANCELED && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_FORMAT && stages==3);
    identity_setup(VENTOY_ANDROID_GPT);
    fail_write=1;
    assert(identity_run(true)==-EIO && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_PARTITIONS);
    identity_setup(VENTOY_ANDROID_GPT);
    fail_flush=1;
    assert(identity_run(true)==-EIO && result.destructive_started);
    assert(result.stage==VENTOY_ANDROID_INSTALL_PARTITIONS);
}
int main(void) {
    identity_success(VENTOY_ANDROID_MBR);
    identity_success(VENTOY_ANDROID_GPT);
    identity_failures();
    success(VENTOY_ANDROID_MBR);
    success(VENTOY_ANDROID_GPT);
    failures();
    return 0;
}
