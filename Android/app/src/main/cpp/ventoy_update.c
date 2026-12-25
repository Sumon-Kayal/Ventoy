/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_update.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>

/* Repair only VTOYEFI's hidden attribute, retaining all other GPT fields. */
static uint32_t update_crc32(const uint8_t *p,size_t n) {
    uint32_t crc=UINT32_MAX;
    while(n--) {
        crc^=*p++;
        for(unsigned i=0;i<8;++i)
            crc=(crc>>1)^(0xedb88320u & (0u-(crc&1u)));
    }
    return ~crc;
}
static void update_put32(uint8_t *p,uint32_t v) {
    for(unsigned i=0;i<4;++i) p[i]=(uint8_t)(v>>(8*i));
}
/* Authorize only the attribute byte and the two GPT checksum fields.
 * Compare against the current sector immediately before each write. */
static int write_gpt_repair_sector(const ventoy_android_block_io *io,
    uint64_t lba,const uint8_t *desired,bool header) {
    uint64_t n=io->sector_count;
    if(n<68 || (header ? (lba!=1 && lba!=n-1)
                       : (lba!=2 && lba!=n-33))) return -EPERM;
    uint8_t old[512];
    int rc=ventoy_android_read(io,lba,1,old);
    if(rc) return rc;
    for(unsigned j=0;j<512;++j) {
        if(old[j]==desired[j]) continue;
        if(header) {
            if(!((j>=16 && j<20) || (j>=88 && j<92))) return -EPERM;
        } else if(j!=183 || desired[j]!=(uint8_t)(old[j]|0x80)) return -EPERM;
    }
    return ventoy_android_write(io,lba,1,desired);
}
static int repair_gpt_attribute(const ventoy_android_block_io *io) {
    ventoy_android_disk_layout layout;
    int rc=ventoy_android_inspect_layout(io,&layout);
    if(rc) return rc;
    if(layout.style!=VENTOY_ANDROID_GPT) return -EINVAL;
    uint8_t entries[16384], headers[2][512], actual[512];
    uint64_t n=io->sector_count;
    rc=ventoy_android_read(io,2,32,entries);
    if(rc) return rc;
    if(entries[183]&0x80) return 0;
    entries[183]|=0x80;
    uint32_t crc=update_crc32(entries,sizeof entries);
    const uint64_t hlba[2]={n-1,1}, elba[2]={n-33,2};
    for(unsigned i=0;i<2;++i) {
        rc=ventoy_android_read(io,hlba[i],1,headers[i]);
        if(rc) return rc;
        uint8_t *h=headers[i];
        uint32_t size=(uint32_t)h[12]|((uint32_t)h[13]<<8)|
            ((uint32_t)h[14]<<16)|((uint32_t)h[15]<<24);
        if(size<92 || size>512) return -EINVAL;
        update_put32(h+88,crc);
        update_put32(h+16,0);
        update_put32(h+16,update_crc32(h,size));
    }
    /* Backup first; publish each header after its entry array. */
    for(unsigned i=0;i<2;++i) {
        rc=write_gpt_repair_sector(io,elba[i],entries,false);
        if(rc) return rc;
        rc=ventoy_android_flush(io);
        if(rc) return rc;
        for(unsigned j=0;j<32;++j) {
            rc=ventoy_android_read(io,elba[i]+j,1,actual);
            if(rc) return rc;
            if(memcmp(actual,entries+j*512,512)) return -EIO;
        }
        rc=write_gpt_repair_sector(io,hlba[i],headers[i],true);
        if(rc) return rc;
        rc=ventoy_android_flush(io);
        if(rc) return rc;
        rc=ventoy_android_read(io,hlba[i],1,actual);
        if(rc) return rc;
        if(memcmp(actual,headers[i],512)) return -EIO;
    }
    return ventoy_android_inspect_layout(io,&layout);
}

static int check_cancelled(const ventoy_android_block_io *io) {
    return io->cancelled && io->cancelled(io->context) ? -ECANCELED : 0;
}

static bool preserve_policy(const ventoy_android_boot_identity *identity) {
    static const uint8_t zero[VENTOY_ANDROID_BOOT_UUID_BYTES]={0};
    return identity && identity->policy==VENTOY_ANDROID_BOOT_UUID_PRESERVE &&
        !memcmp(identity->disk_uuid,zero,sizeof zero);
}
static int read_uuid(const ventoy_android_block_io *io,uint8_t *uuid) {
    uint8_t sector[512];
    static const uint8_t zero[VENTOY_ANDROID_BOOT_UUID_BYTES]={0};
    int rc=ventoy_android_read(io,0,1,sector);
    if (rc) return rc;
    if (sector[510]!=0x55 || sector[511]!=0xaa) return -EINVAL;
    memcpy(uuid,sector+VENTOY_ANDROID_BOOT_UUID_OFFSET,sizeof zero);
    return memcmp(uuid,zero,sizeof zero) ? 0 : -EINVAL;
}
static int check_uuid(const ventoy_android_block_io *io,const uint8_t *expected) {
    uint8_t uuid[VENTOY_ANDROID_BOOT_UUID_BYTES];
    int rc=read_uuid(io,uuid);
    return rc ? rc : memcmp(uuid,expected,sizeof uuid) ? -EINVAL : 0;
}

static bool valid_version(const char *v) {
    if (v[0]<'0' || v[0]>'9') return false;
    for (size_t i=0;i<VENTOY_ANDROID_VERSION_CAPACITY;++i) {
        unsigned char c=(unsigned char)v[i];
        if (!c) return true;
        if (!((c>='0' && c<='9') || (c>='A' && c<='Z') ||
              (c>='a' && c<='z') || c=='.' || c=='-' || c=='_'))
            return false;
    }
    return false;
}

static uint32_t update_le32(const uint8_t *p) {
    return (uint32_t)p[0]|((uint32_t)p[1]<<8)|((uint32_t)p[2]<<16)|((uint32_t)p[3]<<24);
}
static uint64_t update_le64(const uint8_t *p) {
    return update_le32(p)|((uint64_t)update_le32(p+4)<<32);
}
/* Extra partitions are permitted only in the reserved tail, disjoint
 * from each other and all Ventoy update write regions. */
static int read_partition_type(const ventoy_android_block_io *io,
    const ventoy_android_disk_layout *layout,bool *esp) {
    uint8_t sector[512];
    int rc=ventoy_android_read(io,0,1,sector);
    if (rc) return rc;
    uint64_t tail=layout->efi_start+layout->efi_sectors;
    uint64_t limit=io->sector_count-(layout->style==VENTOY_ANDROID_GPT?33:0);
    uint64_t starts[126], ends[126];
    unsigned used=0;
    if (layout->style==VENTOY_ANDROID_MBR) {
        if (sector[450]!=0x07 || (sector[466]!=0xef && sector[466]!=0x0e) ) return -EINVAL;
        for(unsigned j=2;j<4;++j) {
            const uint8_t *p=sector+446+j*16;
            if(!p[4]) continue;
            if(p[4]==0x05 || p[4]==0x0f || p[4]==0x85 || p[4]==0xee) return -EINVAL;
            uint64_t start=update_le32(p+8), count=update_le32(p+12);
            if(!count || start<tail || start>=limit || count>limit-start) return -EINVAL;
            for(unsigned k=0;k<used;++k)
                if(start<ends[k] && starts[k]<start+count) return -EINVAL;
            starts[used]=start; ends[used++]=start+count;
        }
        *esp=sector[466]==0xef;
        return 0;
    }
    static const uint8_t basic[16]={0xa2,0xa0,0xd0,0xeb,0xe5,0xb9,0x33,0x44,
        0x87,0xc0,0x68,0xb6,0xb7,0x26,0x99,0xc7};
    static const uint8_t efi[16]={0x28,0x73,0x2a,0xc1,0x1f,0xf8,0xd2,0x11,
        0xba,0x4b,0x00,0xa0,0xc9,0x3e,0xc9,0x3b};
    static const uint8_t zero[16]={0};
    if (sector[466] || sector[482] || sector[498]) return -EINVAL;
    for (unsigned i=0;i<32;++i) {
        rc=ventoy_android_read(io,2+i,1,sector);
        if (rc) return rc;
        if (!i) {
            if (memcmp(sector,basic,16)) return -EINVAL;
            *esp=!memcmp(sector+128,efi,16);
            if (!*esp && memcmp(sector+128,basic,16)) return -EINVAL;
        }
        for (unsigned j=i?0:2;j<4;++j) {
            const uint8_t *p=sector+j*128;
            if(!memcmp(p,zero,16)) continue;
            uint64_t start=update_le64(p+32), end=update_le64(p+40);
            if(start<tail || start>=limit || end<start || end>=limit) return -EINVAL;
            for(unsigned k=0;k<used;++k)
                if(start<ends[k] && starts[k]<=end) return -EINVAL;
            starts[used]=start; ends[used++]=end+1;
        }
    }
    return 0;
}

typedef struct {
    const ventoy_android_block_io *io;
    const ventoy_android_efi_assets *assets;
    uint64_t start;
} target_reader;
static int target_read(void *context,uint64_t lba,uint32_t count,void *buffer) {
    target_reader *r=context;
    if (lba<r->start || lba-r->start>=VENTOY_ANDROID_EFI_SECTORS ||
        count>VENTOY_ANDROID_EFI_SECTORS-(lba-r->start)) return -ERANGE;
    memcpy(buffer,r->assets->image+(size_t)(lba-r->start)*512,(size_t)count*512);
    return 0;
}
static int target_cancelled(void *context) {
    target_reader *r=context;
    return check_cancelled(r->io)!=0;
}

/* Reuse the installation inspector's version parser by overlaying only
 * the prepared EFI image on the existing read-only disk geometry. */
static int overlay_read(void *context,uint64_t lba,uint32_t count,void *buffer) {
    target_reader *r=context;
    if (lba>=r->start && lba-r->start<VENTOY_ANDROID_EFI_SECTORS)
        return target_read(context,lba,count,buffer);
    if (lba<r->start && count>r->start-lba) return -ERANGE;
    return ventoy_android_read(r->io,lba,count,buffer);
}

static int validate_target(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_boot_identity *identity) {
    if (!valid_version(options->target_version)) return -EINVAL;
    int rc=identity ? ventoy_android_validate_boot_assets_with_identity(io,plan,&options->boot,identity)
        : ventoy_android_validate_boot_assets(io,plan,&options->boot);
    if (rc) return rc;
    rc=ventoy_android_validate_efi_assets(io,plan,&options->efi);
    if (rc) return rc;
    target_reader reader={io,&options->efi,plan->layout.efi_start};
    ventoy_android_block_io overlay={.context=&reader,.sector_count=io->sector_count,
        .sector_size=512,.read=overlay_read,.cancelled=target_cancelled};
    ventoy_android_installation_info target;
    rc=ventoy_android_inspect_installation(&overlay,&target);
    if (rc) return rc;
    if (strcmp(target.version,options->target_version)) return -EINVAL;
    ventoy_android_secure_boot_status expected=
        options->efi.secure_boot==VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED ?
        VENTOY_ANDROID_SECURE_BOOT_ENABLED : VENTOY_ANDROID_SECURE_BOOT_DISABLED;
    if (target.secure_boot!=expected) return -EINVAL;
    return check_cancelled(io);
}

static int preflight_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    ventoy_android_update_plan *plan,const ventoy_android_boot_identity *identity) {
    if (!plan) return -EINVAL;
    memset(plan,0,sizeof *plan);
    if (!io || !options) return -EINVAL;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    int rc=check_cancelled(io);
    if (rc) return rc;
    if (!valid_version(options->target_version)) return -EINVAL;
    ventoy_android_update_plan candidate={0};
    rc=ventoy_android_inspect_installation(io,&candidate.installed);
    if (rc) return rc;
    if (candidate.installed.secure_boot==VENTOY_ANDROID_SECURE_BOOT_UNKNOWN)
        return -EINVAL;
    candidate.partitions.disk_sectors=io->sector_count;
    candidate.partitions.layout=candidate.installed.layout;
    rc=read_partition_type(io,&candidate.installed.layout,
                           &candidate.partitions.efi_system_type);
    if (rc) return rc;
    rc=ventoy_android_validate_existing_partition_plan(io,&candidate.partitions);
    if (rc) return rc;
    rc=validate_target(io,options,&candidate.partitions,identity);
    if (rc) return rc;
    memcpy(candidate.target_version,options->target_version,
           strlen(options->target_version)+1);
    candidate.target_secure_boot=options->efi.secure_boot;
    memcpy(candidate.target_efi_sha256,options->efi.expected_sha256,
           sizeof candidate.target_efi_sha256);
    rc=check_cancelled(io);
    if (rc) return rc;
    *plan=candidate;
    return 0;
}

static bool same_layout(const ventoy_android_disk_layout *a,
                        const ventoy_android_disk_layout *b) {
    return a->style==b->style && a->data_start==b->data_start &&
        a->data_sectors==b->data_sectors && a->efi_start==b->efi_start &&
        a->efi_sectors==b->efi_sectors &&
        a->reserved_tail_sectors==b->reserved_tail_sectors;
}
static bool same_update_plan(const ventoy_android_update_plan *a,
                             const ventoy_android_update_plan *b) {
    return a->partitions.disk_sectors==b->partitions.disk_sectors &&
        a->partitions.efi_system_type==b->partitions.efi_system_type &&
        same_layout(&a->partitions.layout,&b->partitions.layout) &&
        same_layout(&a->installed.layout,&b->installed.layout) &&
        a->installed.secure_boot==b->installed.secure_boot &&
        !strncmp(a->installed.version,b->installed.version,VENTOY_ANDROID_VERSION_CAPACITY) &&
        !strncmp(a->target_version,b->target_version,VENTOY_ANDROID_VERSION_CAPACITY) &&
        a->target_secure_boot==b->target_secure_boot &&
        !memcmp(a->target_efi_sha256,b->target_efi_sha256,sizeof a->target_efi_sha256);
}

typedef struct {
    const ventoy_android_block_io *device;
    const ventoy_android_update_plan *plan;
    const ventoy_android_boot_assets *boot;
    bool boot_stage;
    const uint8_t *uuid;
} update_guard;
static int guarded_read(void *context,uint64_t lba,uint32_t count,void *buffer) {
    update_guard *g=context;
    return ventoy_android_read(g->device,lba,count,buffer);
}
static int guarded_cancelled(void *context) {
    update_guard *g=context;
    return check_cancelled(g->device)!=0;
}
static int guarded_flush(void *context) {
    update_guard *g=context;
    return ventoy_android_flush(g->device);
}
static bool within(uint64_t lba,uint32_t count,uint64_t start,uint64_t length) {
    return count && lba>=start && lba-start<length && count<=length-(lba-start);
}
static int guarded_write(void *context,uint64_t lba,uint32_t count,const void *buffer) {
    update_guard *g=context;
    if (!g->boot_stage) {
        if (!within(lba,count,g->plan->partitions.layout.efi_start,
                    g->plan->partitions.layout.efi_sectors)) return -EPERM;
    } else if (lba==0 && count==1) {
        uint8_t old[512];
        int rc=ventoy_android_read(g->device,0,1,old);
        if (rc) return rc;
        if (g->uuid && (memcmp(old+VENTOY_ANDROID_BOOT_UUID_OFFSET,g->uuid,VENTOY_ANDROID_BOOT_UUID_BYTES) ||
            memcmp((const uint8_t *)buffer+VENTOY_ANDROID_BOOT_UUID_OFFSET,g->uuid,VENTOY_ANDROID_BOOT_UUID_BYTES))) return -EPERM;
        if (memcmp(old+440,(const uint8_t *)buffer+440,72)) return -EPERM;
    } else if (!within(lba,count,g->boot->core_start_sector,
                       g->boot->core_image_size/512u) ||
               lba >= VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE ||
               count > VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE-lba) return -EPERM;
    return ventoy_android_write(g->device,lba,count,buffer);
}
static int update_stage(const ventoy_android_block_io *io,
    ventoy_android_update_result *state,ventoy_android_update_stage stage,
    ventoy_android_update_progress progress,void *context) {
    state->stage=stage;
    if (progress) progress(context,stage);
    return check_cancelled(io);
}

static int verify_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,const ventoy_android_update_plan *plan,
    const ventoy_android_boot_identity *identity,const uint8_t *uuid);

static int update_internal(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    const ventoy_android_update_plan *plan,bool explicitly_authorized,
    ventoy_android_update_progress progress,void *progress_context,
    ventoy_android_update_result *result,const ventoy_android_boot_identity *identity,
    const uint8_t *uuid) {
    ventoy_android_update_result state={.stage=VENTOY_ANDROID_UPDATE_PREFLIGHT};
    ventoy_android_update_plan current;
    int rc;
    if (!explicitly_authorized) {rc=-EPERM;goto done;}
    if (!io || !options || !plan) {rc=-EINVAL;goto done;}
    rc=update_stage(io,&state,VENTOY_ANDROID_UPDATE_PREFLIGHT,progress,progress_context);
    if (rc) goto done;
    if (identity && (!preserve_policy(identity) || !uuid)) {rc=-EINVAL;goto done;}
    rc=preflight_update(io,options,&current,identity);
    if (rc) goto done;
    if (!same_update_plan(plan,&current)) {rc=-EINVAL;goto done;}
    if (identity) {rc=check_uuid(io,uuid);if (rc) goto done;}
    update_guard guard={io,&current,&options->boot,false,uuid};
    ventoy_android_block_io bounded={.context=&guard,.sector_count=io->sector_count,
        .sector_size=io->sector_size,.read=guarded_read,.write=guarded_write,
        .flush=guarded_flush,.cancelled=guarded_cancelled};
    rc=update_stage(io,&state,VENTOY_ANDROID_UPDATE_EFI,progress,progress_context);
    if (rc) goto done;
    if (identity) {rc=check_uuid(io,uuid);if (rc) goto done;}
    state.destructive_started=true;
    rc=ventoy_android_install_efi(&bounded,&current.partitions,&options->efi,true);
    if (rc) goto done;
    rc=update_stage(io,&state,VENTOY_ANDROID_UPDATE_BOOTLOADER,progress,progress_context);
    if (rc) goto done;
    guard.boot_stage=true;
    if (identity) {rc=check_uuid(io,uuid);if (rc) goto done;}
    rc=identity ? ventoy_android_install_bootloader_with_identity(&bounded,&current.partitions,&options->boot,identity,true)
        : ventoy_android_install_bootloader(&bounded,&current.partitions,&options->boot,true);
    if (rc) goto done;
    if (current.partitions.layout.style==VENTOY_ANDROID_MBR) {
        uint8_t sector[512], actual[512];
        rc=ventoy_android_read(io,0,1,sector);
        if (rc) goto done;
        if (sector[446]!=0x80) {
            sector[446]=0x80;
            rc=ventoy_android_write(io,0,1,sector);
            if (rc) goto done;
            rc=ventoy_android_flush(io);
            if (rc) goto done;
            rc=ventoy_android_read(io,0,1,actual);
            if (rc) goto done;
            if (memcmp(sector,actual,sizeof sector)) {rc=-EIO;goto done;}
        }
    }
    if (current.partitions.layout.style==VENTOY_ANDROID_GPT) {
        rc=repair_gpt_attribute(io);
        if (rc) goto done;
    }
    rc=update_stage(io,&state,VENTOY_ANDROID_UPDATE_VERIFY,progress,progress_context);
    if (rc) goto done;
    rc=verify_update(io,options,&current,identity,uuid);
    if (rc) goto done;
    rc=check_cancelled(io);
    if (rc) goto done;
    state.stage=VENTOY_ANDROID_UPDATE_COMPLETE;
    if (progress) progress(progress_context,state.stage);
done:
    state.status=rc;
    if (result) *result=state;
    return rc;
}

static int verify_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    const ventoy_android_update_plan *plan,const ventoy_android_boot_identity *identity,
    const uint8_t *uuid) {
    if (!io || !options || !plan) return -EINVAL;
    if (!io->read) return -ENOSYS;
    int rc=check_cancelled(io);
    if (rc) return rc;
    if (!valid_version(options->target_version) ||
        !valid_version(plan->target_version) ||
        strcmp(options->target_version,plan->target_version) ||
        options->efi.secure_boot!=plan->target_secure_boot ||
        memcmp(options->efi.expected_sha256,plan->target_efi_sha256,
               sizeof plan->target_efi_sha256) ||
        !same_layout(&plan->installed.layout,&plan->partitions.layout))
        return -EINVAL;
    rc=ventoy_android_validate_existing_partition_plan(io,&plan->partitions);
    if (rc) return rc;
    ventoy_android_installation_info actual;
    rc=ventoy_android_inspect_installation(io,&actual);
    if (rc) return rc;
    if (!same_layout(&actual.layout,&plan->partitions.layout)) return -EIO;
    bool esp=false;
    rc=read_partition_type(io,&actual.layout,&esp);
    if (rc) return rc;
    if (esp!=plan->partitions.efi_system_type) return -EIO;
    rc=validate_target(io,options,&plan->partitions,identity);
    if (rc) return rc;
    ventoy_android_secure_boot_status expected=
        options->efi.secure_boot==VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED ?
        VENTOY_ANDROID_SECURE_BOOT_ENABLED : VENTOY_ANDROID_SECURE_BOOT_DISABLED;
    if (strcmp(actual.version,plan->target_version) ||
        actual.secure_boot!=expected) return -EIO;
    rc=check_cancelled(io);
    if (rc) return rc;
    rc=ventoy_android_verify_efi(io,&plan->partitions,&options->efi);
    if (rc) return rc;

    /* validate_target has already checked the core extent and asset sizes.
     * Compare only the bootstrap bytes changed by the bootloader writer. */
    uint8_t buffer[32u*512u];
    rc=ventoy_android_read(io,0,1,buffer);
    if (rc) return rc;
    uint8_t bootstrap[VENTOY_ANDROID_BOOT_BOOTSTRAP_BYTES];
    memcpy(bootstrap,options->boot.mbr_template,sizeof bootstrap);
    memcpy(bootstrap+VENTOY_ANDROID_BOOT_UUID_OFFSET,
           identity ? uuid : buffer+VENTOY_ANDROID_BOOT_UUID_OFFSET,
           VENTOY_ANDROID_BOOT_UUID_BYTES);
    if (memcmp(buffer,bootstrap,sizeof bootstrap) ||
        buffer[510]!=0x55 || buffer[511]!=0xaa) return -EIO;
    uint64_t sectors=options->boot.core_image_size/512u;
    if (sectors > VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE-options->boot.core_start_sector)
        sectors = VENTOY_ANDROID_BOOT_UPDATE_END_EXCLUSIVE-options->boot.core_start_sector;
    for (uint64_t offset=0;offset<sectors;) {
        rc=check_cancelled(io);
        if (rc) return rc;
        uint64_t remaining=sectors-offset;
        uint32_t count=remaining>32u?32u:(uint32_t)remaining;
        rc=ventoy_android_read(io,options->boot.core_start_sector+offset,count,buffer);
        if (rc) return rc;
        if (memcmp(buffer,options->boot.core_image+(size_t)offset*512u,
                   (size_t)count*512u)) return -EIO;
        offset+=count;
    }
    return check_cancelled(io);
}

int ventoy_android_preflight_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,ventoy_android_update_plan *plan) {
    return preflight_update(io,options,plan,NULL);
}
int ventoy_android_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,const ventoy_android_update_plan *plan,
    bool authorized,ventoy_android_update_progress progress,void *context,
    ventoy_android_update_result *result) {
    return update_internal(io,options,plan,authorized,progress,context,result,NULL,NULL);
}
int ventoy_android_verify_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,const ventoy_android_update_plan *plan) {
    return verify_update(io,options,plan,NULL,NULL);
}
int ventoy_android_preflight_update_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    ventoy_android_update_identity_plan *plan) {
    if (!plan) return -EINVAL;
    memset(plan,0,sizeof *plan);
    if (!io || !options || !preserve_policy(&options->identity)) return -EINVAL;
    ventoy_android_update_identity_plan candidate={0};
    int rc=preflight_update(io,&options->options,&candidate.update,&options->identity);
    if (rc) return rc;
    rc=read_uuid(io,candidate.disk_uuid);
    if (rc) return rc;
    rc=check_cancelled(io);
    if (rc) return rc;
    *plan=candidate;
    return 0;
}
int ventoy_android_update_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    const ventoy_android_update_identity_plan *plan,bool authorized,
    ventoy_android_update_progress progress,void *context,
    ventoy_android_update_result *result) {
    if (!authorized || !options || !plan) {
        int rc=authorized ? -EINVAL : -EPERM;
        if (result) *result=(ventoy_android_update_result){
            .stage=VENTOY_ANDROID_UPDATE_PREFLIGHT,.status=rc,.destructive_started=false};
        return rc;
    }
    return update_internal(io,&options->options,&plan->update,authorized,progress,context,
        result,&options->identity,plan->disk_uuid);
}
int ventoy_android_verify_update_with_identity(const ventoy_android_block_io *io,
    const ventoy_android_update_identity_options *options,
    const ventoy_android_update_identity_plan *plan) {
    if (!io || !options || !plan || !preserve_policy(&options->identity)) return -EINVAL;
    int rc=check_uuid(io,plan->disk_uuid);
    if (rc) return rc;
    return verify_update(io,&options->options,&plan->update,&options->identity,plan->disk_uuid);
}
