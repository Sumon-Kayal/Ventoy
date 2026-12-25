/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_efi.h"
#include <assert.h>
#include <errno.h>
#include <string.h>

#define DISK_SECTORS 131072u
static uint8_t disk[DISK_SECTORS][512];
static uint8_t image[VENTOY_ANDROID_EFI_IMAGE_BYTES];
static ventoy_android_efi_assets assets;
static ventoy_android_partition_plan plan;
static unsigned writes, flushes, reads, fail_write, fail_flush, fail_read, cancel_after;
static bool restricted, corrupt;
static uint64_t start;
static int rd(void *ctx,uint64_t lba,uint32_t count,void *buf) {
    (void)ctx;
    assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba);
    if (restricted && lba>=start && lba<start+65536) {
        assert(count<=32 && count<=start+65536-lba);
        if (++reads==fail_read) return -EIO;
    }
    memcpy(buf,disk+lba,(size_t)count*512);
    if (corrupt && writes && lba>=start && lba<start+65536)
        ((uint8_t *)buf)[0]^=1;
    return 0;
}
static int wr(void *ctx,uint64_t lba,uint32_t count,const void *buf) {
    (void)ctx;
    assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba);
    if (restricted) {
        assert(lba>=start && lba-start<65536);
        assert(count<=32 && count<=65536-(lba-start));
    }
    if (++writes==fail_write) return -EIO;
    memcpy(disk+lba,buf,(size_t)count*512);
    return 0;
}
static int sync_disk(void *ctx) {
    (void)ctx;
    return ++flushes==fail_flush ? -EIO : 0;
}
static int cancelled(void *ctx) {
    (void)ctx;
    return cancel_after && writes>=cancel_after;
}
static ventoy_android_block_io io={
    .sector_count=DISK_SECTORS,.sector_size=512,.read=rd,.write=wr,
    .flush=sync_disk,.cancelled=cancelled
};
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
static void setup(ventoy_android_partition_style style) {
    restricted=corrupt=false;
    writes=flushes=reads=fail_write=fail_flush=fail_read=cancel_after=0;
    memset(disk,0,sizeof disk);
    ventoy_android_partition_options p={.style=style,.reserved_tail_sectors=2048,.efi_system_type=true};
    const uint8_t a[16]={1},b[16]={2},c[16]={3};
    assert(!ventoy_android_plan_partitions(&io,&p,&plan));
    assert(!ventoy_android_write_partitions(&io,&plan,a,b,c,true));
    start=plan.layout.efi_start;
    writes=flushes=reads=0;restricted=true;
    make_image();
}
static void validation(void) {
    setup(VENTOY_ANDROID_MBR);
    assert(!ventoy_android_validate_efi_assets(&io,&plan,&assets));
    assets.image_size--;
    assert(ventoy_android_validate_efi_assets(&io,&plan,&assets)==-EINVAL);
    assets.image_size++;
    assets.expected_sha256[0]^=1;
    assert(ventoy_android_validate_efi_assets(&io,&plan,&assets)==-EIO);
    assets.expected_sha256[0]^=1;
    image[510]^=1;
    assert(ventoy_android_validate_efi_assets(&io,&plan,&assets)==-EIO);
    image[510]^=1;
    assets.secure_boot=VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED;
    assert(ventoy_android_validate_efi_assets(&io,&plan,&assets)==-EINVAL);
    assets.secure_boot=VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED;
    ventoy_android_partition_plan invalid=plan;
    invalid.layout.efi_sectors--;
    assert(ventoy_android_validate_efi_assets(&io,&invalid,&assets)!=0);
    assert(!writes && !flushes);
}
static void install(ventoy_android_partition_style style) {
    setup(style);
    uint8_t mbr[512],last[512];
    memcpy(mbr,disk[0],512);memcpy(last,disk[DISK_SECTORS-1],512);
    disk[start-1][0]=0x31;disk[start+65536][0]=0x32;
    assert(ventoy_android_install_efi(&io,&plan,&assets,false)==-EPERM);
    assert(!writes);
    assert(!ventoy_android_install_efi(&io,&plan,&assets,true));
    assert(writes==2048 && flushes==2048 && reads==2048);
    assert(!memcmp(disk+start,image,sizeof image));
    assert(!memcmp(mbr,disk[0],512) && !memcmp(last,disk[DISK_SECTORS-1],512));
    assert(disk[start-1][0]==0x31 && disk[start+65536][0]==0x32);
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    reads=0;
    assert(!ventoy_android_verify_efi(&ro,&plan,&assets));
    assert(reads==2048);
    disk[start+65535][511]^=1;
    assert(ventoy_android_verify_efi(&ro,&plan,&assets)==-EIO);
    disk[start+65535][511]^=1;
    reads=0;fail_read=1;
    assert(ventoy_android_verify_efi(&ro,&plan,&assets)==-EIO);
    assert(writes==2048 && flushes==2048);
}
static void failures(void) {
    setup(VENTOY_ANDROID_MBR);fail_write=2;
    assert(ventoy_android_install_efi(&io,&plan,&assets,true)==-EIO);
    assert(writes==2 && flushes==1);
    setup(VENTOY_ANDROID_GPT);fail_flush=1;
    assert(ventoy_android_install_efi(&io,&plan,&assets,true)==-EIO);
    assert(writes==1 && flushes==1);
    setup(VENTOY_ANDROID_MBR);corrupt=true;
    assert(ventoy_android_install_efi(&io,&plan,&assets,true)==-EIO);
    assert(writes==1 && flushes==1);
    setup(VENTOY_ANDROID_GPT);cancel_after=1;
    assert(ventoy_android_install_efi(&io,&plan,&assets,true)==-ECANCELED);
    assert(writes==1 && flushes==1);
    setup(VENTOY_ANDROID_MBR);disk[0][510]=0;
    assert(ventoy_android_install_efi(&io,&plan,&assets,true)!=0);
    assert(!writes);
}
int main(void) {
    validation();
    install(VENTOY_ANDROID_MBR);
    install(VENTOY_ANDROID_GPT);
    failures();
    return 0;
}
