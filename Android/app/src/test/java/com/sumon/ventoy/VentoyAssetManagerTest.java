package com.sumon.ventoy;

import android.content.res.AssetManager;
import java.io.*;
import java.lang.reflect.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, shadows=VentoyAssetManagerTest.MemoryAssets.class)
public class VentoyAssetManagerTest {
    @Implements(AssetManager.class)
    public static class MemoryAssets {
        static final Map<String,byte[]> files=new HashMap<>();
        @Implementation
        protected InputStream open(String name,int mode) throws IOException {
            byte[] bytes=files.get(name);
            if(bytes==null) throw new FileNotFoundException(name);
            return new ByteArrayInputStream(bytes);
        }
    }
    private static final int EFI=32*1024*1024;
    private static final NativeVentoyBridge.PartitionStyle MBR=NativeVentoyBridge.PartitionStyle.MBR;
    private static final NativeVentoyBridge.PartitionStyle GPT=NativeVentoyBridge.PartitionStyle.GPT;
    private final Properties manifest=new Properties();
    private AssetManager assets(){return RuntimeEnvironment.getApplication().getAssets();}
    private static byte[] hash(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }
    private static String hex(byte[] bytes) {
        StringBuilder out=new StringBuilder();
        for(byte b:bytes) out.append(String.format(Locale.ROOT,"%02x",b&255));
        return out.toString();
    }
    private void put(String name,byte[] bytes) throws Exception {
        MemoryAssets.files.put("ventoy/"+name,bytes);
        manifest.setProperty(name+".sha256",hex(hash(bytes)));
    }
    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream gz=new GZIPOutputStream(out)){gz.write(raw);}
        return out.toByteArray();
    }
    @org.junit.Before public void fixture() throws Exception {
        MemoryAssets.files.clear();
        manifest.setProperty("format","1");
        manifest.setProperty("version","1.0.100");
        for(String scheme:new String[]{"mbr","gpt"}) {
            boolean gpt=scheme.equals("gpt");
            int start=gpt?34:1;
            byte[] boot=new byte[512],core=new byte[(2048-start)*512];
            boot[510]=0x55;boot[511]=(byte)0xaa;
            core[0]=1;
            if(gpt){boot[92]=0x22;core[500]=0x23;}
            put("boot-"+scheme+".img",boot);
            put("core-"+scheme+".img",core);
            manifest.setProperty("core-"+scheme+".img.lba",Integer.toString(start));
        }
        byte[] raw=new byte[EFI];
        for(String mode:new String[]{"secure","plain"}) {
            put("efi-"+mode+".img.gz",gzip(raw));
            manifest.setProperty("efi-"+mode+".img.sha256",hex(hash(raw)));
        }
    }
    @org.junit.After public void clear(){MemoryAssets.files.clear();}
    private byte[] publish() throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        manifest.store(out,null);
        byte[] bytes=out.toByteArray();
        MemoryAssets.files.put("ventoy/manifest.properties",bytes);
        return hash(bytes);
    }
    private VentoyAssetManager manager() throws Exception {
        return new VentoyAssetManager(assets(),publish());
    }
    @Test public void strictDigestDecoding() throws Exception {
        Method parse=VentoyAssetManager.class.getDeclaredMethod("parseDigest",String.class);
        parse.setAccessible(true);
        assertArrayEquals(new byte[32],(byte[])parse.invoke(null,"00".repeat(32)));
        for(String bad:new String[]{null,"","0".repeat(63),"0".repeat(65),"gg".repeat(32)," "+"0".repeat(64)}) {
            InvocationTargetException e=assertThrows(InvocationTargetException.class,
                ()->parse.invoke(null,(Object)bad));
            assertTrue(e.getCause() instanceof IOException);
        }
    }
    @Test public void invalidAnchorAndPreview() throws Exception {
        for(byte[] bad:new byte[][]{null,new byte[31],new byte[33]})
            assertThrows(IllegalArgumentException.class,()->new VentoyAssetManager(assets(),bad));
        if(BuildConfig.VENTOY_MANIFEST_SHA256.isEmpty()) {
            assertFalse(VentoyAssetManager.hasConfiguredTrustAnchor());
            assertFalse(VentoyAssetManager.hasAvailableAssets(assets()));
            assertThrows(IOException.class,()->VentoyAssetManager.fromBuildConfig(assets()));
        }
    }
    @Test public void defensiveAnchorAndValidAssets() throws Exception {
        byte[] digest=publish();
        VentoyAssetManager m=new VentoyAssetManager(assets(),digest);
        Arrays.fill(digest,(byte)0);
        for(NativeVentoyBridge.PartitionStyle style:new NativeVentoyBridge.PartitionStyle[]{MBR,GPT})
            for(boolean secure:new boolean[]{false,true}) {
                VentoyAssetManager.PreparedAssets prepared=m.prepare(style,secure,null);
                assertEquals("1.0.100",prepared.version);
                assertEquals(style,prepared.style);
                assertEquals(secure,prepared.secureBoot);
            }
    }
    @Test public void modifiedManifestRejected() throws Exception {
        VentoyAssetManager m=manager();
        MemoryAssets.files.get("ventoy/manifest.properties")[0]^=1;
        assertThrows(IOException.class,()->m.prepare(MBR,false,null));
    }
    @Test public void missingAssetsRejected() throws Exception {
        VentoyAssetManager m=manager();
        MemoryAssets.files.remove("ventoy/boot-mbr.img");
        IOException e=assertThrows(IOException.class,()->m.prepare(MBR,false,null));
        assertTrue(e.getMessage().contains("boot-mbr.img"));
    }
    @Test public void invalidMetadataRejected() throws Exception {
        for(String[] pair:new String[][]{{"format","2"},{"version","bad"},{"core-mbr.img.lba","2"}}) {
            String old=manifest.getProperty(pair[0]);
            manifest.setProperty(pair[0],pair[1]);
            VentoyAssetManager m=manager();
            assertThrows(IOException.class,()->m.prepare(MBR,false,null));
            manifest.setProperty(pair[0],old);
        }
    }
    @Test public void normalizedUuidAndGptPatchesRequired() throws Exception {
        byte[] boot=MemoryAssets.files.get("ventoy/boot-mbr.img");
        boot[384]=1;put("boot-mbr.img",boot);
        VentoyAssetManager m=manager();
        assertThrows(IOException.class,()->m.prepare(MBR,false,null));
        byte[] gpt=MemoryAssets.files.get("ventoy/boot-gpt.img");
        gpt[92]=0;put("boot-gpt.img",gpt);
        VentoyAssetManager n=manager();
        assertThrows(IOException.class,()->n.prepare(GPT,false,null));
        gpt[92]=0x22;put("boot-gpt.img",gpt);
        byte[] core=MemoryAssets.files.get("ventoy/core-gpt.img");
        core[500]=0;put("core-gpt.img",core);
        VentoyAssetManager p=manager();
        assertThrows(IOException.class,()->p.prepare(GPT,false,null));
    }
    @Test public void compressedAndRawAuthentication() throws Exception {
        VentoyAssetManager m=manager();
        byte[] compressed=MemoryAssets.files.get("ventoy/efi-plain.img.gz");
        compressed[0]^=1;
        assertThrows(IOException.class,()->m.prepare(MBR,false,null));
        compressed[0]^=1;
        manifest.setProperty("efi-plain.img.sha256","00".repeat(32));
        VentoyAssetManager n=manager();
        assertThrows(IOException.class,()->n.prepare(MBR,false,null));
    }
    @Test public void oversizedDecompressionRejected() throws Exception {
        put("efi-plain.img.gz",gzip(new byte[EFI+1]));
        VentoyAssetManager m=manager();
        assertThrows(IOException.class,()->m.prepare(MBR,false,null));
    }
    @Test public void cancellationPreventsPreparation() throws Exception {
        VentoyAssetManager m=manager();
        NativeVentoyBridge.OperationListener listener=new NativeVentoyBridge.OperationListener(){
            public boolean isCancelled(){return true;}
            public void onProgress(int stage){fail("Unexpected progress");}
        };
        assertThrows(InterruptedIOException.class,()->m.prepare(MBR,false,listener));
    }
}
