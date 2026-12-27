/* SPDX-License-Identifier: GPL-3.0-or-later */
#include "ventoy_efi.h"
#include "ventoy_fat_session.h"
#include <errno.h>
#include <string.h>

static uint32_t rotr(uint32_t x, unsigned n) {
    return (x >> n) | (x << (32 - n));
}
static void sha_block(uint32_t h[8], const uint8_t *p) {
    static const uint32_t k[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    };
    uint32_t w[64];
    for (unsigned i=0;i<16;++i)
        w[i]=(uint32_t)p[4*i]<<24|(uint32_t)p[4*i+1]<<16|
             (uint32_t)p[4*i+2]<<8|p[4*i+3];
    for (unsigned i=16;i<64;++i) {
        uint32_t x=w[i-15], y=w[i-2];
        w[i]=w[i-16]+(rotr(x,7)^rotr(x,18)^(x>>3))+w[i-7]+
             (rotr(y,17)^rotr(y,19)^(y>>10));
    }
    uint32_t a=h[0],b=h[1],c=h[2],d=h[3],e=h[4],f=h[5],g=h[6],z=h[7];
    for (unsigned i=0;i<64;++i) {
        uint32_t t=z+(rotr(e,6)^rotr(e,11)^rotr(e,25))+((e&f)^(~e&g))+k[i]+w[i];
        uint32_t u=(rotr(a,2)^rotr(a,13)^rotr(a,22))+((a&b)^(a&c)^(b&c));
        z=g;g=f;f=e;e=d+t;d=c;c=b;b=a;a=t+u;
    }
    h[0]+=a;h[1]+=b;h[2]+=c;h[3]+=d;h[4]+=e;h[5]+=f;h[6]+=g;h[7]+=z;
}
/* The image length is fixed and divisible by 64. */
static int check_digest(const ventoy_android_block_io *io,
                        const ventoy_android_efi_assets *a) {
    uint32_t h[8]={0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
                   0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    for (size_t i=0;i<a->image_size;i+=64) {
        if (i%65536==0 && io->cancelled && io->cancelled(io->context))
            return -ECANCELED;
        sha_block(h,a->image+i);
    }
    uint8_t pad[64]={0x80};
    uint64_t bits=(uint64_t)a->image_size*8;
    for (unsigned i=0;i<8;++i) pad[63-i]=(uint8_t)(bits>>(8*i));
    sha_block(h,pad);
    unsigned diff=0;
    for (unsigned i=0;i<32;++i)
        diff|=(uint8_t)(h[i/4]>>(24-8*(i%4)))^a->expected_sha256[i];
    return diff ? -EIO : 0;
}
static uint32_t le16(const uint8_t *p) {
    return p[0]|(uint32_t)p[1]<<8;
}
static uint32_t le32(const uint8_t *p) {
    return le16(p)|le16(p+2)<<16;
}
static int validate_bpb(const uint8_t *b) {
    uint32_t spc=b[13], reserved=le16(b+14), fats=b[16];
    uint32_t roots=le16(b+17), total=le16(b+19), fat=le16(b+22);
    if (!total) total=le32(b+32);
    if (b[510]!=0x55 || b[511]!=0xaa || le16(b+11)!=512 ||
        !spc || spc>128 || (spc&(spc-1)) || !reserved ||
        !fats || fats>2 || total!=VENTOY_ANDROID_EFI_SECTORS) return -EINVAL;
    bool fat32=!fat;
    if (fat32) fat=le32(b+36);
    uint64_t overhead=(uint64_t)reserved+(uint64_t)fats*fat+
                      ((uint64_t)roots*32+511)/512;
    if (!fat || overhead>=total) return -EINVAL;
    uint64_t clusters=(total-overhead)/spc;
    if (fat32) {
        uint32_t root=le32(b+44);
        if (roots || clusters<65525 || root<2 || root>clusters+1 ||
            (uint64_t)fat*128<clusters+2) return -EINVAL;
    } else if (!roots || clusters<4085 || clusters>=65525 ||
               (uint64_t)fat*256<clusters+2) return -EINVAL;
    return 0;
}
typedef struct {
    const ventoy_android_efi_assets *assets;
    const ventoy_android_block_io *device;
    uint64_t start;
} image_reader;
static int image_read(void *context,uint64_t lba,uint32_t count,void *buffer) {
    image_reader *r=context;
    if (lba<r->start || lba-r->start>=VENTOY_ANDROID_EFI_SECTORS ||
        count>VENTOY_ANDROID_EFI_SECTORS-(lba-r->start)) return -ERANGE;
    memcpy(buffer,r->assets->image+(size_t)(lba-r->start)*512,(size_t)count*512);
    return 0;
}
static int image_cancelled(void *context) {
    image_reader *r=context;
    return r->device->cancelled && r->device->cancelled(r->device->context);
}
int ventoy_android_validate_efi_assets(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets) {
    int rc=ventoy_android_validate_existing_partition_plan(io,plan);
    if (rc) return rc;
    if (!assets || !assets->image ||
        assets->image_size!=VENTOY_ANDROID_EFI_IMAGE_BYTES ||
        (assets->secure_boot!=VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED &&
         assets->secure_boot!=VENTOY_ANDROID_EFI_SECURE_BOOT_DISABLED)) return -EINVAL;
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    rc=check_digest(io,assets);
    if (rc) return rc;
    rc=validate_bpb(assets->image);
    if (rc) return rc;
    image_reader reader={assets,io,plan->layout.efi_start};
    ventoy_android_block_io memory={
        .context=&reader,.sector_count=io->sector_count,.sector_size=512,
        .read=image_read,.cancelled=image_cancelled
    };
    ventoy_android_fat_session *session=NULL;
    rc=ventoy_android_fat_session_open(&memory,&plan->layout,&session);
    if (rc) return rc;
    uint8_t magic[2];
    size_t n=0;
    rc=ventoy_android_fat_session_read(session,"/EFI/BOOT/BOOTX64.EFI",magic,sizeof magic,&n);
    if (!rc && (n!=2 || magic[0]!='M' || magic[1]!='Z')) rc=-EINVAL;
    if (!rc) {
        int marker=ventoy_android_fat_session_exists(session,"/EFI/BOOT/grubx64_real.efi");
        if (marker<0) rc=marker;
        else if ((marker!=0)!=(assets->secure_boot==VENTOY_ANDROID_EFI_SECURE_BOOT_ENABLED))
            rc=-EINVAL;
    }
    if (!rc) {
        rc=ventoy_android_fat_session_read(session,"/grub/grub.cfg",magic,1,&n);
        if (!rc && n!=1) rc=-EINVAL;
    }
    ventoy_android_fat_session_close(session);
    if (!rc && image_cancelled(&reader)) rc=-ECANCELED;
    return rc;
}

/* Require the complete supported on-disk layout to match before writing. */
static int check_existing_layout(const ventoy_android_block_io *io,
                                 const ventoy_android_partition_plan *plan) {
    ventoy_android_disk_layout actual;
    int rc = ventoy_android_inspect_layout(io, &actual);
    if (rc) return rc;
    const ventoy_android_disk_layout *expected = &plan->layout;
    if (actual.style != expected->style ||
        actual.data_start != expected->data_start ||
        actual.data_sectors != expected->data_sectors ||
        actual.efi_start != expected->efi_start ||
        actual.efi_sectors != expected->efi_sectors ||
        actual.reserved_tail_sectors != expected->reserved_tail_sectors)
        return -EINVAL;
    return 0;
}

int ventoy_android_install_efi(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets,
    bool explicitly_authorized) {
    if (!explicitly_authorized) return -EPERM;
    int rc = ventoy_android_validate_existing_partition_plan(io, plan);
    if (rc) return rc;
    if (!io->read || !io->write || !io->flush) return -ENOSYS;
    rc = ventoy_android_validate_efi_assets(io, plan, assets);
    if (rc) return rc;
    rc = check_existing_layout(io, plan);
    if (rc) return rc;

    const uint64_t start = plan->layout.efi_start;
    const uint64_t sectors = plan->layout.efi_sectors;
    if (sectors != VENTOY_ANDROID_EFI_SECTORS ||
        start >= io->sector_count || sectors > io->sector_count - start)
        return -ERANGE;

    uint8_t actual[VENTOY_ANDROID_EFI_BATCH_SECTORS * 512u];
    for (uint64_t offset = 0; offset < sectors;) {
        if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
        uint64_t remaining = sectors - offset;
        uint32_t count = remaining > VENTOY_ANDROID_EFI_BATCH_SECTORS
            ? VENTOY_ANDROID_EFI_BATCH_SECTORS : (uint32_t)remaining;
        size_t bytes = (size_t)count * 512u;
        size_t image_offset = (size_t)offset * 512u;
        if (image_offset >= assets->image_size ||
            bytes > assets->image_size - image_offset) return -ERANGE;
        const uint8_t *expected = assets->image + image_offset;
        rc = ventoy_android_write(io, start + offset, count, expected);
        if (rc) return rc;
        /* Flush completed writes even if cancellation arrived during write. */
        rc = ventoy_android_flush(io);
        if (rc) return rc;
        rc = ventoy_android_read(io, start + offset, count, actual);
        if (rc) return rc;
        if (memcmp(actual, expected, bytes)) return -EIO;
        offset += count;
    }
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    return 0;
}

int ventoy_android_verify_efi(
    const ventoy_android_block_io *io,
    const ventoy_android_partition_plan *plan,
    const ventoy_android_efi_assets *assets) {
    int rc = ventoy_android_validate_existing_partition_plan(io, plan);
    if (rc) return rc;
    if (!io->read) return -ENOSYS;
    rc = ventoy_android_validate_efi_assets(io, plan, assets);
    if (rc) return rc;
    rc = check_existing_layout(io, plan);
    if (rc) return rc;

    const uint64_t start = plan->layout.efi_start;
    const uint64_t sectors = plan->layout.efi_sectors;
    if (sectors != VENTOY_ANDROID_EFI_SECTORS ||
        start >= io->sector_count || sectors > io->sector_count - start)
        return -ERANGE;

    uint8_t actual[VENTOY_ANDROID_EFI_BATCH_SECTORS * 512u];
    for (uint64_t offset = 0; offset < sectors;) {
        if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
        uint64_t remaining = sectors - offset;
        uint32_t count = remaining > VENTOY_ANDROID_EFI_BATCH_SECTORS
            ? VENTOY_ANDROID_EFI_BATCH_SECTORS : (uint32_t)remaining;
        size_t bytes = (size_t)count * 512u;
        size_t image_offset = (size_t)offset * 512u;
        if (image_offset >= assets->image_size ||
            bytes > assets->image_size - image_offset) return -ERANGE;
        rc = ventoy_android_read(io, start + offset, count, actual);
        if (rc) return rc;
        if (memcmp(actual, assets->image + image_offset, bytes)) return -EIO;
        offset += count;
    }
    if (io->cancelled && io->cancelled(io->context)) return -ECANCELED;
    return 0;
}
