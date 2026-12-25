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
    /** Stream boundary: authentication and bounds checking are independent of Android I/O. */
    @FunctionalInterface
    interface AssetSource {
        InputStream open(String path) throws IOException;
    }

    private final AssetSource assets;
    private final byte[] manifestDigest;

    VentoyAssetManager(AssetSource assets,byte[] trustedManifestDigest) {
        this.assets=Objects.requireNonNull(assets,"assets");
        if (trustedManifestDigest==null || trustedManifestDigest.length!=32)
            throw new IllegalArgumentException("Trusted manifest SHA-256 required");
        this.manifestDigest=trustedManifestDigest.clone();
    }

    /** Empty configuration is intentionally preview-only, never an implicit trust anchor. */
    static boolean hasConfiguredTrustAnchor() {
        return BuildConfig.VENTOY_MANIFEST_SHA256.matches("[0-9a-fA-F]{64}");
    }

    /** Authenticate the packaged manifest before exposing a runtime loader.
     * Individual assets are authenticated again when prepared for an operation. */
    static VentoyAssetManager fromBuildConfig(AssetManager assets) throws IOException {
        String configured=BuildConfig.VENTOY_MANIFEST_SHA256;
        if (configured.isEmpty())
            throw new IOException("No trusted Ventoy assets configured; preview-only build");
        byte[] digest;
        try {
            digest=parseDigest(configured);
        } catch (IOException e) {
            throw new IOException("Invalid build-time Ventoy manifest SHA-256",e);
        }
        Objects.requireNonNull(assets,"assets");
        return fromTrustedSource(path -> assets.open(path,AssetManager.ACCESS_STREAMING),digest);
    }

    static VentoyAssetManager fromTrustedSource(AssetSource assets,byte[] digest) throws IOException {
        VentoyAssetManager manager=new VentoyAssetManager(assets,digest);
        Properties manifest=manager.authenticatedManifest(null);
        for (String name:new String[]{"boot-mbr.img","boot-gpt.img","core-mbr.img",
                "core-gpt.img","efi-secure.img.gz","efi-plain.img.gz"}) {
            parseDigest(manifest.getProperty(name+".sha256"));
            try (InputStream in=assets.open(ROOT+name)) {
                if (in.read()==-1) throw new IOException("Empty Ventoy asset: "+name);
            } catch (IOException e) {
                throw new IOException("Missing or unreadable Ventoy asset: "+name,e);
            }
        }
        parseDigest(manifest.getProperty("efi-secure.img.sha256"));
        parseDigest(manifest.getProperty("efi-plain.img.sha256"));
        number(manifest,"core-mbr.img.lba",1,1);
        number(manifest,"core-gpt.img.lba",34,34);
        return manager;
    }

    /** Availability is a manifest and inventory check, not authorization to write. */
    static boolean hasAvailableAssets(AssetManager assets) {
        if (!hasConfiguredTrustAnchor()) return false;
        try {
            fromBuildConfig(assets);
            return true;
        } catch (IOException e) {
            return false;
        }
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
        InputStream opened;
        try {
            opened=assets.open(ROOT+name);
        } catch (IOException e) {
            throw new IOException("Missing or unreadable Ventoy asset: "+name,e);
        }
        try (InputStream in=opened) {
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

    private Properties authenticatedManifest(NativeVentoyBridge.OperationListener listener)
            throws IOException {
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
        return p;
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
        Properties p=authenticatedManifest(listener);
        String version=p.getProperty("version");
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
