/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "../../main/cpp/ventoy_update.h"
#include <assert.h>
#include <errno.h>
#include <string.h>
#define DISK_SECTORS 131072u
static uint8_t disk[DISK_SECTORS][512], before[DISK_SECTORS][512];
static uint8_t image[VENTOY_ANDROID_EFI_IMAGE_BYTES], mbr[512],core[33*512];
static ventoy_android_efi_assets assets;
static ventoy_android_partition_plan partitions;
static ventoy_android_update_options options;
static ventoy_android_update_plan plan;
static ventoy_android_update_result result;
static unsigned reads,writes,flushes,fail_read,fail_write,fail_flush,stages;
static int cancel_stage;
static bool stop,guard,identity_guard,repair_expected;
static unsigned repairs;
static uint64_t allowed_start,allowed_end;
static ventoy_android_update_stage stage;
static int rd(void *ctx,uint64_t lba,uint32_t count,void *buf) {
    (void)ctx;assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba);
    if (++reads==fail_read) return -EIO;
    memcpy(buf,disk+lba,(size_t)count*512);return 0;
}
static int wr(void *ctx,uint64_t lba,uint32_t count,const void *buf) {
    (void)ctx;assert(lba<DISK_SECTORS && count<=DISK_SECTORS-lba && count<=32);
    if (guard) {
        uint64_t start=partitions.layout.efi_start;
        if (stage==VENTOY_ANDROID_UPDATE_EFI)
            assert(lba>=start && lba+count<=start+65536);
        else {
            assert(stage==VENTOY_ANDROID_UPDATE_BOOTLOADER);
            const uint8_t *proposed=buf;
            bool metadata=repair_expected && count==1 &&
                partitions.layout.style==VENTOY_ANDROID_GPT &&
                (lba==1 || lba==2 || lba==DISK_SECTORS-33 || lba==DISK_SECTORS-1);
            if(metadata) {
                bool header=lba==1 || lba==DISK_SECTORS-1;
                for(unsigned i=0;i<512;++i)
                    if(proposed[i]!=disk[lba][i]) {
                        if(header) assert((i>=16 && i<20) || (i>=88 && i<92));
                        else assert(i==183 && proposed[i]==(uint8_t)(disk[lba][i]|0x80));
                    }
                ++repairs;
            } else {
                assert((lba==0 && count==1) || (lba>=allowed_start && lba+count<=2040 && lba+count<=allowed_end));
                if (!lba) {
                    bool active=repair_expected && partitions.layout.style==VENTOY_ANDROID_MBR &&
                        disk[0][446]!=0x80 && proposed[446]==0x80;
                    for(unsigned i=440;i<512;++i)
                        if(!active || i!=446) assert(proposed[i]==disk[0][i]);
                    if(active) ++repairs;
                    if(identity_guard) assert(!memcmp(proposed+384,disk[0]+384,16));
                }
            }
        }
    }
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
static void make_image(bool secure) {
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

    const char *cfg=secure?"set VENTOY_VERSION=1.0.100\n":"set VENTOY_VERSION=1.0.99\n";
    entry(cluster(3),"GRUB    CFG",32,5,(unsigned)strlen(cfg));
    entry(cluster(4),"BOOTX64 EFI",32,6,2);
    memcpy(cluster(5),cfg,strlen(cfg));memcpy(cluster(6),"MZ",2);
    if (secure) {
        const char shortname[]="GRUBX6~1EFI", name[]="grubx64_real.efi";
        const unsigned offsets[]={1,3,5,7,9,14,16,18,20,22,24,28,30};
        uint8_t sum=0;
        for(unsigned i=0;i<11;++i) sum=(uint8_t)(((sum&1)<<7)+(sum>>1)+(uint8_t)shortname[i]);
        for(unsigned j=0;j<2;++j) {
            unsigned seq=2-j;uint8_t *p=cluster(4)+32+j*32;
            p[0]=(uint8_t)(seq|(seq==2?64:0));p[11]=15;p[13]=sum;
            for(unsigned k=0;k<13;++k) {
                unsigned n=(seq-1)*13+k;
                put16(p+offsets[k],n<sizeof name-1?(uint8_t)name[n]:n==sizeof name-1?0:65535);
            }
        }
        entry(cluster(4)+96,shortname,32,7,2);memcpy(cluster(7),"MZ",2);
    }
    /* Independently computed with Python hashlib. */
    static const uint8_t old_digest[32]={0xaf,0x4e,0xd1,0xa4,0x21,0x95,0x81,0x7c,0x8a,0xf6,0xcc,0xf2,0x97,0xef,0x87,0xba,0xbc,0xee,0x9e,0x3b,0x40,0x14,0x16,0x75,0xe6,0x0f,0xc9,0x68,0xaf,0xca,0x8f,0x33};
    static const uint8_t new_digest[32]={0xd5,0x46,0x52,0xff,0xe8,0x7d,0x5b,0xd8,0x43,0xe2,0xf7,0x30,0x0c,0x0c,0x80,0x3b,0x67,0xa2,0x1a,0x30,0x07,0x63,0x62,0x8c,0x45,0x51,0xac,0x11,0xa8,0x92,0xae,0xda};
    assets=(ventoy_android_efi_assets){.image=image,.image_size=sizeof image,
        .secure_boot=secure?VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED:VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED};
    memcpy(assets.expected_sha256,secure?new_digest:old_digest,32);
}
static void progress(void *ctx,ventoy_android_update_stage s) {
    (void)ctx;assert((unsigned)s==stages++);stage=s;
    if ((int)s==cancel_stage) stop=true;
}
static void setup(ventoy_android_partition_style style) {
    guard=stop=identity_guard=repair_expected=false;cancel_stage=-1;repairs=0;
    allowed_start=34;allowed_end=67;
    reads=writes=flushes=fail_read=fail_write=fail_flush=stages=0;
    memset(disk,0,sizeof disk);
    ventoy_android_partition_options p={.style=style,.reserved_tail_sectors=2048,.efi_system_type=true};
    const uint8_t a[16]={1},b[16]={2},c[16]={3};
    assert(!ventoy_android_plan_partitions(&io,&p,&partitions));
    assert(!ventoy_android_write_partitions(&io,&partitions,a,b,c,true));
    make_image(false);
    memcpy(disk+partitions.layout.efi_start,image,sizeof image);
    memset(disk+partitions.layout.data_start,0x5a,(size_t)partitions.layout.data_sectors*512);
    uint64_t tail=partitions.layout.efi_start+65536;
    memset(disk+tail,0xa5,(size_t)partitions.layout.reserved_tail_sectors*512);
    memcpy(before,disk,sizeof disk);
    make_image(true);
    memset(mbr,0x42,sizeof mbr);mbr[510]=0x55;mbr[511]=0xaa;
    memset(core,0x37,sizeof core);
    options=(ventoy_android_update_options){.target_version="1.0.100",
        .boot={.mbr_template=mbr,.mbr_template_size=sizeof mbr,
            .core_image=core,.core_image_size=sizeof core,.core_start_sector=34},.efi=assets};
    writes=flushes=reads=0;guard=true;
    assert(!ventoy_android_preflight_update(&io,&options,&plan));
    assert(!strcmp(plan.installed.version,"1.0.99"));
    assert(plan.installed.secure_boot==VENTOY_ANDROID_SECURE_BOOT_DISABLED);
    assert(!writes && !flushes);
}
static int run(bool auth) {
    return ventoy_android_update(&io,&options,&plan,auth,progress,NULL,&result);
}
static void success(ventoy_android_partition_style style) {
    setup(style);assert(!run(true));
    assert(result.stage==VENTOY_ANDROID_UPDATE_COMPLETE && stages==5 && !result.status);
    assert(result.destructive_started);
    assert(!memcmp(disk[0]+440,before[0]+440,72));
    for(uint64_t i=1;i<DISK_SECTORS;++i)
        if (!(i>=34 && i<67) && !(i>=partitions.layout.efi_start && i<partitions.layout.efi_start+65536))
            assert(!memcmp(disk[i],before[i],512));
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    unsigned w=writes,f=flushes;
    assert(!ventoy_android_verify_update(&ro,&options,&plan));
    const uint64_t bad[]={0,34,partitions.layout.efi_start+65535};
    for(unsigned i=0;i<3;++i) {
        disk[bad[i]][0]^=1;
        assert(ventoy_android_verify_update(&ro,&options,&plan)!=0);
        disk[bad[i]][0]^=1;
    }
    assert(!ventoy_android_verify_update(&ro,&options,&plan));
    assert(writes==w && flushes==f);
}
static void failures(void) {
    setup(VENTOY_ANDROID_MBR);unsigned r=reads;
    assert(run(false)==-EPERM && reads==r && !writes && !stages);
    plan.target_efi_sha256[0]^=1;
    assert(run(true)==-EINVAL && !writes && !result.destructive_started);
    setup(VENTOY_ANDROID_GPT);strcpy(options.target_version,"1.0.101");
    assert(ventoy_android_preflight_update(&io,&options,&plan)!=0 && !writes);
    setup(VENTOY_ANDROID_GPT);options.efi.expected_sha256[0]^=1;
    assert(ventoy_android_preflight_update(&io,&options,&plan)!=0 && !writes);
    setup(VENTOY_ANDROID_MBR);stop=true;
    assert(run(true)==-ECANCELED && !writes && !result.destructive_started);
    setup(VENTOY_ANDROID_MBR);cancel_stage=VENTOY_ANDROID_UPDATE_BOOTLOADER;
    assert(run(true)==-ECANCELED && result.destructive_started && stages==3);
    setup(VENTOY_ANDROID_MBR);fail_read=reads+1;
    assert(run(true)==-EIO && !writes && !result.destructive_started);
    setup(VENTOY_ANDROID_GPT);fail_write=1;
    assert(run(true)==-EIO && result.destructive_started && stages==2);
    setup(VENTOY_ANDROID_GPT);fail_flush=1;
    assert(run(true)==-EIO && result.destructive_started && stages==2);
    assert(result.stage==VENTOY_ANDROID_UPDATE_EFI);
}
static uint8_t full_core[2047*512];
static ventoy_android_update_identity_options identified;
static ventoy_android_update_identity_plan bound;
static void identity_setup(ventoy_android_partition_style style) {
    setup(style);
    memset(disk[0]+384,0x71,16);
    memset(disk[0]+440,0x91,4);
    memcpy(before[0],disk[0],512);
    identified=(ventoy_android_update_identity_options){.options=options,
        .identity={.policy=VENTOY_ANDROID_BOOT_UUID_PRESERVE}};
    allowed_start=style==VENTOY_ANDROID_GPT?34:1;
    allowed_end=2048;
    memset(disk+2040,0xa5,8*512);
    memcpy(before+2040,disk+2040,8*512);
    identity_guard=true;
    memset(full_core,0x37,sizeof full_core);
    memset(mbr+384,0,16);
    if(style==VENTOY_ANDROID_GPT) {mbr[92]=0x22;full_core[500]=0x23;}
    identified.options.boot.core_start_sector=allowed_start;
    identified.options.boot.core_image=full_core;
    identified.options.boot.core_image_size=(allowed_end-allowed_start)*512;
    assert(!ventoy_android_preflight_update_with_identity(&io,&identified,&bound));
    assert(!memcmp(bound.disk_uuid,disk[0]+384,16));
    assert(!strcmp(bound.update.installed.version,"1.0.99"));
    assert(bound.update.installed.secure_boot==VENTOY_ANDROID_SECURE_BOOT_DISABLED);
    assert(!writes && !flushes);
}
static int identity_run(bool auth) {
    return ventoy_android_update_with_identity(&io,&identified,&bound,auth,progress,NULL,&result);
}
static void identity_success(ventoy_android_partition_style style) {
    identity_setup(style);
    assert(!identity_run(true));
    assert(result.stage==VENTOY_ANDROID_UPDATE_COMPLETE && stages==5 && !result.status);
    assert(result.destructive_started);
    uint8_t expected[440];
    memcpy(expected,mbr,sizeof expected);
    memcpy(expected+384,before[0]+384,16);
    assert(!memcmp(disk[0],expected,sizeof expected));
    assert(!memcmp(disk[0]+440,before[0]+440,72));
    assert(!memcmp(disk+allowed_start,full_core,(2040-allowed_start)*512));
    assert(!memcmp(disk+2040,before+2040,8*512));
    assert(!memcmp(disk+partitions.layout.efi_start,image,sizeof image));
    for(uint64_t i=1;i<DISK_SECTORS;++i)
        if (!(i>=allowed_start && i<allowed_end) &&
            !(i>=partitions.layout.efi_start && i<partitions.layout.efi_start+65536))
            assert(!memcmp(disk[i],before[i],512));
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    ventoy_android_installation_info info;
    assert(!ventoy_android_inspect_installation(&ro,&info));
    assert(!strcmp(info.version,"1.0.100"));
    assert(info.secure_boot==VENTOY_ANDROID_SECURE_BOOT_ENABLED);
    unsigned w=writes,f=flushes;
    assert(!ventoy_android_verify_update_with_identity(&ro,&identified,&bound));
    const uint64_t bad[]={0,0,allowed_start,2039,partitions.layout.efi_start+65535};
    const unsigned offsets[]={384,0,0,511,0};
    for(unsigned i=0;i<sizeof bad/sizeof bad[0];++i) {
        disk[bad[i]][offsets[i]]^=1;
        assert(ventoy_android_verify_update_with_identity(&ro,&identified,&bound)!=0);
        disk[bad[i]][offsets[i]]^=1;
    }
    assert(!ventoy_android_verify_update_with_identity(&ro,&identified,&bound));
    assert(writes==w && flushes==f);
}
/* Create an independently checksummed older layout requiring exactly one
 * permitted metadata repair, with an existing data start later than 2048. */
static uint32_t fixture_crc(const uint8_t *data,size_t size) {
    uint32_t r=0xffffffffu;
    while(size--) {
        r^=*data++;
        for(int i=0;i<8;++i) r=(r>>1)^((r&1)?0xedb88320u:0);
    }
    return r^0xffffffffu;
}
static void metadata_repair(ventoy_android_partition_style style) {
    identity_setup(style);
    uint64_t start=partitions.layout.data_start+8;
    if(style==VENTOY_ANDROID_MBR) {
        disk[0][446]=0;
        put32(disk[0]+454,(uint32_t)start);
        put32(disk[0]+458,(uint32_t)(partitions.layout.efi_start-start));
    } else {
        const uint64_t entries[]={2,DISK_SECTORS-33};
        const uint64_t headers[]={1,DISK_SECTORS-1};
        for(unsigned i=0;i<2;++i) {
            uint8_t *e=disk[entries[i]],*h=disk[headers[i]];
            put32(e+32,(uint32_t)start);
            e[183]&=0x7f;
            put32(h+88,fixture_crc(e,16384));
            put32(h+16,0);
            put32(h+16,fixture_crc(h,92));
        }
    }
    memcpy(before,disk,sizeof disk);
    assert(!ventoy_android_preflight_update_with_identity(&io,&identified,&bound));
    assert(bound.update.partitions.layout.data_start==start);
    assert(!ventoy_android_validate_existing_partition_plan(&io,&bound.update.partitions));
    assert(ventoy_android_validate_partition_plan(&io,&bound.update.partitions)==-EINVAL);
    assert(!writes && !flushes);
    repair_expected=true;
    assert(!identity_run(true));
    assert(result.stage==VENTOY_ANDROID_UPDATE_COMPLETE && result.destructive_started);
    assert(repairs==(style==VENTOY_ANDROID_GPT?4u:1u));
    assert(!memcmp(disk[0]+384,before[0]+384,16));
    if(style==VENTOY_ANDROID_MBR) assert(disk[0][446]==0x80);
    else {
        assert((disk[2][183]&0x80) && (disk[DISK_SECTORS-33][183]&0x80));
        assert(!memcmp(disk[2],disk[DISK_SECTORS-33],16384));
    }
    for(uint64_t lba=0;lba<DISK_SECTORS;++lba) {
        if(lba>=allowed_start && lba<2040) continue;
        if(lba>=partitions.layout.efi_start && lba<partitions.layout.efi_start+65536)
            continue;
        for(unsigned i=0;i<512;++i) {
            if(!lba && (i<384 || (i>=400 && i<440) ||
                        (style==VENTOY_ANDROID_MBR && i==446))) continue;
            if(style==VENTOY_ANDROID_GPT) {
                if((lba==2 || lba==DISK_SECTORS-33) && i==183) continue;
                if((lba==1 || lba==DISK_SECTORS-1) &&
                   ((i>=16 && i<20) || (i>=88 && i<92))) continue;
            }
            assert(disk[lba][i]==before[lba][i]);
        }
    }
    ventoy_android_block_io ro=io;ro.write=NULL;ro.flush=NULL;
    assert(!ventoy_android_verify_update_with_identity(&ro,&identified,&bound));
}
static void identity_failures(void) {
    identity_setup(VENTOY_ANDROID_MBR);
    unsigned r=reads;
    assert(identity_run(false)==-EPERM && reads==r && !writes && !stages);
    bound.disk_uuid[0]^=1;
    assert(identity_run(true)!=0 && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_GPT);
    disk[0][384]^=1;
    assert(identity_run(true)!=0 && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_GPT);
    bound.update.partitions.disk_sectors--;
    assert(identity_run(true)!=0 && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_MBR);
    memset(disk[0]+384,0,16);
    assert(ventoy_android_preflight_update_with_identity(&io,&identified,&bound)!=0);
    const uint8_t zero[16]={0};
    assert(!memcmp(bound.disk_uuid,zero,16) && !writes);
    identity_setup(VENTOY_ANDROID_MBR);stop=true;
    assert(identity_run(true)==-ECANCELED && !writes && !result.destructive_started);
    identity_setup(VENTOY_ANDROID_MBR);cancel_stage=VENTOY_ANDROID_UPDATE_BOOTLOADER;
    assert(identity_run(true)==-ECANCELED && result.destructive_started && stages==3);
    identity_setup(VENTOY_ANDROID_GPT);fail_write=1;
    assert(identity_run(true)==-EIO && result.destructive_started && stages==2);
    identity_setup(VENTOY_ANDROID_GPT);fail_flush=1;
    assert(identity_run(true)==-EIO && result.destructive_started && stages==2);
    assert(result.stage==VENTOY_ANDROID_UPDATE_EFI);
}
int main(void) {
    identity_success(VENTOY_ANDROID_MBR);
    identity_success(VENTOY_ANDROID_GPT);
    identity_failures();
    metadata_repair(VENTOY_ANDROID_MBR);
    metadata_repair(VENTOY_ANDROID_GPT);
    success(VENTOY_ANDROID_MBR);success(VENTOY_ANDROID_GPT);failures();return 0;
}
