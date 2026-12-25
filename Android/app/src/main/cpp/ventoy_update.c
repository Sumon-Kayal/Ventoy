/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_update.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>

static int check_cancelled(const ventoy_android_block_io *io) {
    return io->cancelled && io->cancelled(io->context) ? -ECANCELED : 0;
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

/* Accept only supported two-partition layouts; do not infer type from
 * Secure Boot configuration. Extra partitions could overlap update areas. */
static int read_partition_type(const ventoy_android_block_io *io,
    const ventoy_android_disk_layout *layout,bool *esp) {
    uint8_t sector[512];
    int rc=ventoy_android_read(io,0,1,sector);
    if (rc) return rc;
    if (layout->style==VENTOY_ANDROID_MBR) {
        if (sector[450]!=0x07 || (sector[466]!=0xef && sector[466]!=0x0e) ||
            sector[482] || sector[498]) return -EINVAL;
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
        for (unsigned j=i?0:2;j<4;++j)
            if (memcmp(sector+j*128,zero,16)) return -EINVAL;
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
    const ventoy_android_partition_plan *plan) {
    if (!valid_version(options->target_version)) return -EINVAL;
    int rc=ventoy_android_validate_boot_assets(io,plan,&options->boot);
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

int ventoy_android_preflight_update(const ventoy_android_block_io *io,
    const ventoy_android_update_options *options,
    ventoy_android_update_plan *plan) {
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
    rc=ventoy_android_validate_partition_plan(io,&candidate.partitions);
    if (rc) return rc;
    rc=validate_target(io,options,&candidate.partitions);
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
