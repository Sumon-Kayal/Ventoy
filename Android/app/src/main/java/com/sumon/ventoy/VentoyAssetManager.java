package com.sumon.ventoy;

import android.content.res.AssetManager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

/** Loads release-prepared assets. The manifest digest must be supplied by
 * trusted application code, independently of the packaged manifest.
 * No disk access or on-device bootloader patching occurs here. */
final class VentoyAssetManager {
    private static final String ROOT="ventoy/";
    private static final int EFI_BYTES=32*1024*1024;
    private static final int SECTOR_BYTES=512;
    private static final int CORE_END=2048;
    private static final int UUID_OFFSET=384;
    private static final int UUID_BYTES=16;
    private final AssetManager assets;
    private final byte[] manifestDigest;

    VentoyAssetManager(AssetManager assets,byte[] trustedManifestDigest) {
        this.assets=Objects.requireNonNull(assets,"assets");
        if (trustedManifestDigest==null || trustedManifestDigest.length!=32)
            throw new IllegalArgumentException("Trusted manifest SHA-256 required");
        this.manifestDigest=trustedManifestDigest.clone();
    }

    static final class PreparedAssets {
        final String version;
        final NativeVentoyBridge.PartitionStyle style;
        final boolean secureBoot;
        final NativeVentoyBridge.InstallationAssets nativeAssets;
        private PreparedAssets(String version,NativeVentoyBridge.PartitionStyle style,
                boolean secureBoot,NativeVentoyBridge.InstallationAssets nativeAssets) {
            this.version=version;this.style=style;this.secureBoot=secureBoot;
            this.nativeAssets=nativeAssets;
        }
    }

    private static void checkCancelled(NativeVentoyBridge.OperationListener listener)
            throws IOException {
        if (Thread.currentThread().isInterrupted() || (listener!=null && listener.isCancelled()))
            throw new java.io.InterruptedIOException("Ventoy asset preparation cancelled");
    }

    private static byte[] readBounded(InputStream in,int max,
            NativeVentoyBridge.OperationListener listener) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream(Math.min(max,65536));
        byte[] buffer=new byte[16384];
        for (;;) {
            checkCancelled(listener);
            int n=in.read(buffer,0,Math.min(buffer.length,max-out.size()+1));
            if (n<0) break;
            if (n==0) throw new IOException("Asset stream made no progress");
            if (n>max-out.size()) throw new IOException("Asset exceeds size limit");
            out.write(buffer,0,n);
        }
        checkCancelled(listener);
        return out.toByteArray();
    }

    private byte[] read(String name,int max,NativeVentoyBridge.OperationListener listener)
            throws IOException {
        checkCancelled(listener);
        try (InputStream in=assets.open(ROOT+name,AssetManager.ACCESS_STREAMING)) {
            return readBounded(in,max,listener);
        }
    }

    private static byte[] parseDigest(String value) throws IOException {
        if (value==null || !value.matches("[0-9a-fA-F]{64}"))
            throw new IOException("Missing or invalid SHA-256 manifest entry");
        byte[] digest=new byte[32];
        for(int i=0;i<32;i++) digest[i]=(byte)Integer.parseInt(value.substring(i*2,i*2+2),16);
        return digest;
    }

    private static void verify(byte[] bytes,byte[] expected,
            NativeVentoyBridge.OperationListener listener) throws IOException {
        try {
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            for(int i=0;i<bytes.length;) {
                checkCancelled(listener);
                int n=Math.min(65536,bytes.length-i);
                sha.update(bytes,i,n);i+=n;
            }
            if (!MessageDigest.isEqual(sha.digest(),expected))
                throw new IOException("Ventoy asset SHA-256 mismatch");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable",e);
        }
    }

    private static long number(Properties p,String key,long min,long max) throws IOException {
        String s=p.getProperty(key);
        if(s==null || !s.matches("[0-9]{1,10}")) throw new IOException("Invalid manifest: "+key);
        long n=Long.parseLong(s);
        if(n<min || n>max) throw new IOException("Manifest value out of range: "+key);
        return n;
    }

    /** Manifest format 1: fixed filenames, per-file SHA-256 and core LBA.
     * Release tooling must prepare scheme-specific core images and EFI variants
     * using upstream-compatible transformations before packaging. EFI gzip
     * containers are bounded and authenticated before decompression.
     * Bootstrap templates must have a zeroed reference UUID; the native
     * engine injects or preserves the actual disk identity at execution. */
    PreparedAssets prepare(NativeVentoyBridge.PartitionStyle style,boolean secureBoot,
            NativeVentoyBridge.OperationListener listener) throws IOException {
        Objects.requireNonNull(style,"style");
        byte[] manifest=read("manifest.properties",16384,listener);
        verify(manifest,manifestDigest,listener);
        Properties p=new Properties();
        try (InputStream in=new ByteArrayInputStream(manifest)) {
            p.load(in);
        } catch (IllegalArgumentException e) {
            throw new IOException("Malformed asset manifest",e);
        }
        if (!"1".equals(p.getProperty("format"))) throw new IOException("Unsupported manifest format");
        String version=p.getProperty("version");
        if(version==null || !version.matches("[0-9][A-Za-z0-9._-]{0,62}"))
            throw new IOException("Invalid Ventoy asset version");
        String scheme=style==NativeVentoyBridge.PartitionStyle.GPT?"gpt":"mbr";
        String mode=secureBoot?"secure":"plain";
        String mbrName="boot-"+scheme+".img";
        String coreName="core-"+scheme+".img";
        String efiName="efi-"+mode+".img.gz";
        boolean gpt=style==NativeVentoyBridge.PartitionStyle.GPT;
        int expectedStart=gpt?34:1;
        long start=number(p,coreName+".lba",expectedStart,expectedStart);
        int coreMax=(CORE_END-expectedStart)*SECTOR_BYTES;
        byte[] mbr=read(mbrName,SECTOR_BYTES,listener);
        byte[] core=read(coreName,coreMax,listener);
        verify(mbr,parseDigest(p.getProperty(mbrName+".sha256")),listener);
        verify(core,parseDigest(p.getProperty(coreName+".sha256")),listener);
        if(mbr.length!=SECTOR_BYTES || core.length==0 ||
                core.length%SECTOR_BYTES!=0 || core.length/SECTOR_BYTES>CORE_END-start ||
                mbr[510]!=0x55 || mbr[511]!=(byte)0xaa)
            throw new IOException("Invalid boot asset geometry or signature");
        for(int i=UUID_OFFSET;i<UUID_OFFSET+UUID_BYTES;i++)
            if(mbr[i]!=0) throw new IOException("Reference boot UUID must be normalized");
        if(gpt && (mbr[92]!=0x22 || core[17908-34*SECTOR_BYTES]!=0x23))
            throw new IOException("Invalid GPT bootloader patches");
        byte[] compressed=read(efiName,EFI_BYTES+65536,listener);
        verify(compressed,parseDigest(p.getProperty(efiName+".sha256")),listener);
        byte[] efi;
        try (InputStream in=new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            efi=readBounded(in,EFI_BYTES,listener);
        }
        if(efi.length!=EFI_BYTES) throw new IOException("Invalid EFI image size");
        byte[] digest=parseDigest(p.getProperty("efi-"+mode+".img.sha256"));
        verify(efi,digest,listener);
        checkCancelled(listener);
        try {
            return new PreparedAssets(version,style,secureBoot,
                    new NativeVentoyBridge.InstallationAssets(mbr,core,efi,digest,start));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid native Ventoy assets",e);
        }
    }
}
