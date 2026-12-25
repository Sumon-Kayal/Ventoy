package com.sumon.ventoy;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import org.junit.Test;
import static org.junit.Assert.*;

public class NativeVentoyBridgeTest {
    private static final long BLOCKS = 131072;
    private static long[] metadata(long style, long secureBoot) {
        return new long[]{style, 2048, 4096, 6144, 65536,
                BLOCKS - 6144 - 65536 - (style == 2 ? 33 : 0), secureBoot};
    }

    // Exercise the private JNI result decoder without loading native code
    // or widening the production constructor's visibility.
    private static NativeVentoyBridge.InstallationInfo decode(
            String version, long[] values, long blocks) throws Exception {
        Constructor<NativeVentoyBridge.InstallationInfo> constructor =
                NativeVentoyBridge.InstallationInfo.class.getDeclaredConstructor(
                        String.class, long[].class, long.class);
        constructor.setAccessible(true);
        try {
            return constructor.newInstance(version, values, blocks);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof IOException)
                throw (IOException) failure.getCause();
            throw failure;
        }
    }

    @Test public void validMetadataAndPartitionStyles() throws Exception {
        for (long style = 1; style <= 2; style++) {
            long[] values = metadata(style, 2);
            NativeVentoyBridge.InstallationInfo info = decode("1.2.3", values, BLOCKS);
            assertEquals("1.2.3", info.version);
            assertEquals(style == 1 ? NativeVentoyBridge.PartitionStyle.MBR
                    : NativeVentoyBridge.PartitionStyle.GPT, info.partitionStyle);
            assertEquals(2048L, info.dataStart);
            assertEquals(4096L, info.dataSectors);
            assertEquals(6144L, info.efiStart);
            assertEquals(65536L, info.efiSectors);
            assertEquals(values[5], info.reservedTailSectors);
            values[1] = 0;
            assertEquals(2048L, info.dataStart);
        }
    }

    @Test public void secureBootMapping() throws Exception {
        NativeVentoyBridge.SecureBootStatus[] expected = {
                NativeVentoyBridge.SecureBootStatus.UNKNOWN,
                NativeVentoyBridge.SecureBootStatus.DISABLED,
                NativeVentoyBridge.SecureBootStatus.ENABLED};
        for (int i = 0; i < expected.length; i++)
            assertEquals(expected[i], decode("1.2.3", metadata(1, i), BLOCKS).secureBoot);
        for (long invalid : new long[]{-1, 3, Long.MAX_VALUE})
            assertThrows(IOException.class, () -> decode("1.2.3", metadata(1, invalid), BLOCKS));
    }

    @Test public void versionValidation() throws Exception {
        for (String valid : new String[]{"1.2.3", "1.2.3-beta", "2.0_RC1", "1" + "a".repeat(62)})
            assertEquals(valid, decode(valid, metadata(1, 0), BLOCKS).version);
        for (String invalid : new String[]{null, "", "beta", " 1.2.3", "1.2.3 ",
                "1.2.3\n", "1/2", "1;2", "1" + "a".repeat(63)})
            assertThrows(IOException.class, () -> decode(invalid, metadata(1, 0), BLOCKS));
    }

    @Test public void invalidGeometryAndStyle() {
        long[][] changes = {{0, 0}, {0, 3}, {1, 2047}, {2, 0}, {2, -1},
                {2, Long.MAX_VALUE}, {3, 6143}, {3, Long.MAX_VALUE},
                {4, 65535}, {4, Long.MAX_VALUE}};
        for (long[] change : changes) {
            long[] values = metadata(1, 0);
            values[(int) change[0]] = change[1];
            assertThrows(IOException.class, () -> decode("1.2.3", values, BLOCKS));
        }
        for (long blocks : new long[]{0, 2048, 71679})
            assertThrows(IOException.class, () -> decode("1.2.3", metadata(1, 0), blocks));
    }

    @Test public void reservedSpaceValidation() throws Exception {
        for (long style : new long[]{1, 2}) {
            long[] values = metadata(style, 0);
            long expected = values[5];
            for (long invalid : new long[]{-1, expected - 1, expected + 1, Long.MAX_VALUE}) {
                values[5] = invalid;
                assertThrows(IOException.class, () -> decode("1.2.3", values, BLOCKS));
            }
            values[5] = 0;
            long exactBlocks = 6144 + 65536 + (style == 2 ? 33 : 0);
            assertEquals(0L, decode("1.2.3", values, exactBlocks).reservedTailSectors);
        }
        long[] gpt = metadata(2, 0);
        gpt[5] += 33;
        assertThrows(IOException.class, () -> decode("1.2.3", gpt, BLOCKS));
    }

    private static NativeVentoyBridge.InstallationConfiguration config() {
        return new NativeVentoyBridge.InstallationConfiguration(
                NativeVentoyBridge.PartitionStyle.MBR,0,false,false,0,123,"Ventoy",
                null,null,null);
    }

    @Test public void randomConfigurationIdentityAndDefensiveCopy() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i=0;i<64;i++) {
            NativeVentoyBridge.InstallationConfiguration c=config();
            byte[] uuid=c.diskUuid();
            assertEquals(16,uuid.length);
            assertFalse(java.util.Arrays.equals(new byte[16],uuid));
            assertTrue(seen.add(java.util.Arrays.toString(uuid)));
            byte[] saved=uuid.clone();
            uuid[0]^=1;
            assertArrayEquals(saved,c.diskUuid());
        }
    }

    @Test public void uuidDecoderRejectsInvalidIdentity() throws Exception {
        java.lang.reflect.Method method=NativeVentoyBridge.class.getDeclaredMethod(
                "checkedUuid",byte[].class);
        method.setAccessible(true);
        for (byte[] bad : new byte[][]{null,new byte[15],new byte[16],new byte[17]}) {
            InvocationTargetException e=assertThrows(InvocationTargetException.class,
                    () -> method.invoke(null,(Object)bad));
            assertTrue(e.getCause() instanceof IOException);
        }
        byte[] uuid=new byte[16];uuid[0]=1;
        byte[] copy=(byte[])method.invoke(null,(Object)uuid);
        uuid[0]=2;
        assertEquals(1,copy[0]);
    }

    @Test public void fullBootExtentsAndInvalidAssets() {
        byte[] boot=new byte[512],efi=new byte[32*1024*1024],digest=new byte[32];
        boot[510]=0x55;boot[511]=(byte)0xaa;
        byte[] mbrCore=new byte[2047*512],gptCore=new byte[2014*512];
        assertEquals(1L,new NativeVentoyBridge.InstallationAssets(
                boot,mbrCore,efi,digest,1).coreStart);
        boot[92]=0x22;gptCore[500]=0x23;
        assertEquals(34L,new NativeVentoyBridge.InstallationAssets(
                boot,gptCore,efi,digest,34).coreStart);
        for(long start:new long[]{0,2,33,35,2048})
            assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                    boot,gptCore,efi,digest,start));
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,mbrCore,efi,digest,34));
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,new byte[2048*512],efi,digest,1));
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,new byte[513],efi,digest,1));
        boot[92]=0;
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,gptCore,efi,digest,34));
        boot[92]=0x22;gptCore[500]=0;
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,gptCore,efi,digest,34));
        boot[510]=0;
        assertThrows(IllegalArgumentException.class,()->new NativeVentoyBridge.InstallationAssets(
                boot,mbrCore,efi,digest,1));
    }

    private static void nativeMethod(String name,Class<?>... types) throws Exception {
        java.lang.reflect.Method m=NativeVentoyBridge.class.getDeclaredMethod(name,types);
        assertTrue(java.lang.reflect.Modifier.isNative(m.getModifiers()));
        assertEquals(int.class,m.getReturnType());
        assertArrayEquals(new Class<?>[]{IOException.class},m.getExceptionTypes());
    }

    @Test public void identityJniSignatures() throws Exception {
        Class<?> d=ScsiBlockDevice.class,l=NativeVentoyBridge.OperationListener.class,
                b=byte[].class,p=long[].class;
        nativeMethod("preflightInstallWithIdentityNative",d,l,p,char[].class,b,b,b,b,b,p,b,b);
        nativeMethod("installWithIdentityNative",d,l,p,char[].class,b,b,b,b,b,p,b,b,
                boolean.class,int[].class);
        nativeMethod("preflightUpdateWithIdentityNative",d,l,String.class,long.class,int.class,
                b,b,b,b,p,String[].class,b,b);
        nativeMethod("updateWithIdentityNative",d,l,String.class,long.class,int.class,
                b,b,b,b,p,String[].class,b,b,boolean.class,int[].class);
        nativeMethod("preflightInstallNative",d,l,p,char[].class,b,b,b,b,b,p);
        nativeMethod("preflightUpdateNative",d,l,String.class,long.class,int.class,
                b,b,b,b,p,String[].class,b);
    }

    @Test public void authorizationAndFailurePropagation() {
        assertThrows(SecurityException.class,()->NativeVentoyBridge.install(null,null,false,null));
        assertThrows(SecurityException.class,()->NativeVentoyBridge.update(null,null,false,null));
        IOException cause=new IOException("USB failure");
        NativeVentoyBridge.InstallationFailure install=
                new NativeVentoyBridge.InstallationFailure(-5,4,true,cause);
        assertSame(cause,install.getCause());
        assertTrue(install.destructiveStarted);
        assertEquals(NativeVentoyBridge.InstallationStage.BOOTLOADER,install.stage);
        NativeVentoyBridge.UpdateFailure update=
                new NativeVentoyBridge.UpdateFailure(-125,2,true,cause);
        assertSame(cause,update.getCause());
        assertEquals(-125,update.nativeStatus);
        assertTrue(update.destructiveStarted);
        assertEquals(NativeVentoyBridge.UpdateStage.BOOTLOADER,update.stage);
    }

    @Test public void cancellationListenerAndCallbackException() throws Exception {
        Class<?> type=Class.forName("com.sumon.ventoy.NativeVentoyBridge$NativeListener");
        Constructor<?> ctor=type.getDeclaredConstructor(NativeVentoyBridge.OperationListener.class);
        ctor.setAccessible(true);
        RuntimeException failure=new RuntimeException("callback failure");
        NativeVentoyBridge.OperationListener listener=(NativeVentoyBridge.OperationListener)
                ctor.newInstance(new NativeVentoyBridge.OperationListener() {
                    public boolean isCancelled(){return true;}
                    public void onProgress(int stage){throw failure;}
                });
        assertTrue(listener.isCancelled());
        assertSame(failure,assertThrows(RuntimeException.class,()->listener.onProgress(0)));
        NativeVentoyBridge.OperationListener empty=(NativeVentoyBridge.OperationListener)
                ctor.newInstance((Object)null);
        try {
            Thread.currentThread().interrupt();
            assertTrue(empty.isCancelled());
        } finally {Thread.interrupted();}
    }

    @Test public void planIdentityFieldsArePrivateFinal() throws Exception {
        for(Class<?> type:new Class<?>[]{NativeVentoyBridge.InstallationPlan.class,
                NativeVentoyBridge.UpdatePlan.class}) {
            java.lang.reflect.Field field=type.getDeclaredField("diskUuid");
            assertEquals(byte[].class,field.getType());
            assertTrue(java.lang.reflect.Modifier.isPrivate(field.getModifiers()));
            assertTrue(java.lang.reflect.Modifier.isFinal(field.getModifiers()));
            assertEquals(byte[].class,type.getDeclaredMethod("diskUuid").getReturnType());
        }
    }
}
