package com.sumon.ventoy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;

/** Internal synchronous bridge; does not own the USB connection. */
final class NativeVentoyBridge {
    private static final boolean AVAILABLE = load();

    private NativeVentoyBridge() {}

    private static boolean load() {
        try {
            System.loadLibrary("ventoy_usb_recovery");
            return true;
        } catch (UnsatisfiedLinkError | SecurityException failure) {
            return false;
        }
    }

    static void read(ScsiBlockDevice device, long lba, int count,
                     ByteBuffer destination) throws IOException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(destination, "destination");
        if (device.getBlockSize() != 512 || lba < 0 || count <= 0
                || lba >= device.getBlockCount()
                || count > device.getBlockCount() - lba)
            throw new IllegalArgumentException("Unsupported block range");
        long bytes = (long) count * 512;
        if (!destination.isDirect() || destination.isReadOnly()
                || bytes > destination.remaining())
            throw new IllegalArgumentException("Writable direct buffer required");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native read cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = readNative(device, lba, count, destination.slice());
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy read binding unavailable", failure);
        }
        if (result != 0) throw new IOException("Native read failed: " + result);
        destination.position(destination.position() + (int) bytes);
    }

    private static native int readNative(ScsiBlockDevice device, long lba,
                                         int count, ByteBuffer destination);

    /** Internal only: caller must obtain explicit authorization for disk writes. */
    static void writeVerified(ScsiBlockDevice device, long lba, int count,
                              ByteBuffer source) throws IOException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(source, "source");
        if (device.getBlockSize() != 512 || lba < 0 || count <= 0
                || lba >= device.getBlockCount()
                || count > device.getBlockCount() - lba)
            throw new IllegalArgumentException("Unsupported block range");
        long bytes = (long) count * 512;
        if (!source.isDirect() || bytes > source.remaining())
            throw new IllegalArgumentException("Direct source buffer required");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native write cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = writeNative(device, lba, count, source.slice());
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy write binding unavailable", failure);
        }
        if (result != 0)
            throw new IOException("Native write failed: " + result
                    + "; disk contents may have changed");
        source.position(source.position() + (int) bytes);
    }

    private static native int writeNative(ScsiBlockDevice device, long lba,
                                          int count, ByteBuffer source);

    /** Flush completed writes, including after cancellation. Internal only. */
    static void flush(ScsiBlockDevice device) throws IOException {
        Objects.requireNonNull(device, "device");
        if (device.getBlockSize() != 512 || device.getBlockCount() <= 0)
            throw new IllegalArgumentException("Unsupported disk geometry");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        int result;
        try {
            result = flushNative(device);
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy flush binding unavailable", failure);
        }
        if (result != 0)
            throw new IOException("Native cache flush failed: " + result
                    + "; write durability unknown");
    }

    private static native int flushNative(ScsiBlockDevice device);

    enum PartitionStyle { MBR, GPT }

    enum SecureBootStatus { UNKNOWN, DISABLED, ENABLED }

    /** Immutable, read-only installation identification result. */
    static final class InstallationInfo {
        final String version;
        final PartitionStyle partitionStyle;
        final long dataStart;
        final long dataSectors;
        final long efiStart;
        final long efiSectors;
        final long reservedTailSectors;
        final SecureBootStatus secureBoot;

        private InstallationInfo(String version, long[] metadata, long blocks)
                throws IOException {
            if (version == null || !version.matches("[0-9][A-Za-z0-9._-]{0,62}"))
                throw new IOException("Invalid native Ventoy version");
            this.version = version;
            if (metadata[0] == 1) partitionStyle = PartitionStyle.MBR;
            else if (metadata[0] == 2) partitionStyle = PartitionStyle.GPT;
            else throw new IOException("Unknown native partition style");
            dataStart = metadata[1];
            dataSectors = metadata[2];
            efiStart = metadata[3];
            efiSectors = metadata[4];
            reservedTailSectors = metadata[5];
            long limit = blocks - (partitionStyle == PartitionStyle.GPT ? 33 : 0);
            if (dataStart != 2048 || dataSectors <= 0 || dataStart >= limit
                    || dataSectors > limit - dataStart
                    || efiStart != dataStart + dataSectors || efiStart >= limit
                    || efiSectors != 65536 || efiSectors > limit - efiStart
                    || reservedTailSectors != limit - efiStart - efiSectors)
                throw new IOException("Invalid native partition metadata");
            if (metadata[6] == 0) secureBoot = SecureBootStatus.UNKNOWN;
            else if (metadata[6] == 1) secureBoot = SecureBootStatus.DISABLED;
            else if (metadata[6] == 2) secureBoot = SecureBootStatus.ENABLED;
            else throw new IOException("Unknown native Secure Boot status");
        }
    }

    /** Inspect an existing installation without writing to the USB device.
     * Call on a worker thread with exclusive logical access to the device.
     * Secure Boot describes EFI file markers, not firmware state.
     */
    static InstallationInfo inspect(ScsiBlockDevice device) throws IOException {
        Objects.requireNonNull(device, "device");
        long blocks = device.getBlockCount();
        if (device.getBlockSize() != 512 || blocks <= 0)
            throw new IllegalArgumentException("Unsupported disk geometry");
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native inspection cancelled");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
        String[] version = new String[1];
        long[] metadata = new long[7];
        int result;
        try {
            result = inspectNative(device, version, metadata);
        } catch (UnsatisfiedLinkError failure) {
            throw new IOException("Native Ventoy inspection binding unavailable", failure);
        }
        if (Thread.currentThread().isInterrupted())
            throw new IOException("Native inspection cancelled");
        if (result != 0)
            throw new IOException("Native installation inspection failed: " + result);
        return new InstallationInfo(version[0], metadata, blocks);
    }

    private static native int inspectNative(ScsiBlockDevice device,
                                            String[] version, long[] metadata);

    /** Listener runs synchronously on the worker thread. No device access or reentry. */
    interface OperationListener {
        boolean isCancelled();
        void onProgress(int stage);
    }

    private static final class NativeListener implements OperationListener {
        private final OperationListener delegate;
        NativeListener(OperationListener delegate) { this.delegate = delegate; }
        public boolean isCancelled() {
            return Thread.currentThread().isInterrupted()
                    || (delegate != null && delegate.isCancelled());
        }
        public void onProgress(int stage) {
            if (delegate != null) delegate.onProgress(stage);
        }
    }

    static final class InstallationAssets {
        private final byte[] mbr, core, efi, digest;
        final long coreStart;
        InstallationAssets(byte[] mbr, byte[] core, byte[] efi, byte[] digest,
                           long coreStart) {
            this.mbr = checkedCopy(mbr, 512, 512);
            this.core = checkedCopy(core, 512, 2047 * 512);
            this.efi = checkedCopy(efi, 32 * 1024 * 1024, 32 * 1024 * 1024);
            this.digest = checkedCopy(digest, 32, 32);
            if (core.length % 512 != 0 || (coreStart != 1 && coreStart != 34)
                    || core.length / 512 > 2048 - coreStart
                    || (coreStart == 34 && (this.mbr[92] != 0x22
                        || this.core[500] != 0x23))
                    || this.mbr[510] != 0x55 || this.mbr[511] != (byte) 0xaa)
                throw new IllegalArgumentException("Invalid boot assets");
            this.coreStart = coreStart;
        }
    }

    private static byte[] checkedCopy(byte[] bytes, int min, int max) {
        Objects.requireNonNull(bytes, "asset");
        if (bytes.length < min || bytes.length > max)
            throw new IllegalArgumentException("Invalid asset length");
        return bytes.clone();
    }

    private static byte[] newDiskUuid() {
        byte[] uuid = new byte[16];
        java.security.SecureRandom random = new java.security.SecureRandom();
        do { random.nextBytes(uuid); } while (zeroUuid(uuid));
        return uuid;
    }

    private static boolean zeroUuid(byte[] uuid) {
        int bits = 0;
        for (byte b : uuid) bits |= b;
        return bits == 0;
    }

    private static byte[] checkedUuid(byte[] uuid) throws IOException {
        if (uuid == null || uuid.length != 16 || zeroUuid(uuid))
            throw new IOException("Invalid native disk UUID");
        return uuid.clone();
    }

    /** GPT GUIDs use EFI mixed-endian encoding, not UUID network byte order. */
    private static void putGuid(byte[] out, int offset, java.util.UUID id) {
        Objects.requireNonNull(id, "GUID");
        long hi = id.getMostSignificantBits(), lo = id.getLeastSignificantBits();
        int[] shifts = {32,40,48,56,16,24,0,8};
        for (int i = 0; i < 8; i++) out[offset+i] = (byte)(hi >>> shifts[i]);
        for (int i = 0; i < 8; i++) out[offset+8+i] = (byte)(lo >>> (56-8*i));
    }

    static final class InstallationConfiguration {
        final PartitionStyle style;
        final long reservedSectors;
        final boolean efiSystemType, secureBoot;
        final int sectorsPerCluster;
        final long volumeSerial;
        final String label;
        private final byte[] guids;
        private final byte[] diskUuid;
        InstallationConfiguration(PartitionStyle style, long reservedSectors,
                boolean efiSystemType, boolean secureBoot, int sectorsPerCluster,
                long volumeSerial, String label, java.util.UUID diskGuid,
                java.util.UUID dataGuid, java.util.UUID efiGuid) {
            this.style = Objects.requireNonNull(style, "style");
            this.label = Objects.requireNonNull(label, "label");
            if (reservedSectors < 0 || volumeSerial < 0 || volumeSerial > 0xffffffffL
                    || sectorsPerCluster < 0 || sectorsPerCluster > 65536
                    || (sectorsPerCluster & (sectorsPerCluster-1)) != 0
                    || label.length() > 11)
                throw new IllegalArgumentException("Invalid installation configuration");
            for (int i=0; i<label.length(); i++) {
                char c=label.charAt(i);
                if (c < 32 || "\"*/:<>?\\|".indexOf(c)>=0)
                    throw new IllegalArgumentException("Invalid volume label");
                if (Character.isHighSurrogate(c)) {
                    if (++i>=label.length() || !Character.isLowSurrogate(label.charAt(i)))
                        throw new IllegalArgumentException("Invalid volume label");
                } else if (Character.isLowSurrogate(c))
                    throw new IllegalArgumentException("Invalid volume label");
            }
            this.reservedSectors=reservedSectors;
            this.efiSystemType=efiSystemType;
            this.secureBoot=secureBoot;
            this.sectorsPerCluster=sectorsPerCluster;
            this.volumeSerial=volumeSerial;
            diskUuid=newDiskUuid();
            guids=new byte[48];
            if (style==PartitionStyle.GPT) {
                java.util.UUID zero=new java.util.UUID(0,0);
                if (diskGuid==null || dataGuid==null || efiGuid==null
                        || zero.equals(diskGuid) || zero.equals(dataGuid) || zero.equals(efiGuid)
                        || diskGuid.equals(dataGuid) || diskGuid.equals(efiGuid)
                        || dataGuid.equals(efiGuid))
                    throw new IllegalArgumentException("Distinct nonzero GPT GUIDs required");
                putGuid(guids,0,diskGuid);putGuid(guids,16,dataGuid);putGuid(guids,32,efiGuid);
            }
        }
        byte[] diskUuid() { return diskUuid.clone(); }
        private long[] encode(InstallationAssets a) {
            return new long[]{style==PartitionStyle.MBR?1:2,reservedSectors,
                    efiSystemType?1:0,sectorsPerCluster,volumeSerial,a.coreStart,secureBoot?1:0};
        }
    }

    enum InstallationStage { PREFLIGHT, PARTITIONS, FORMAT, EFI, BOOTLOADER, VERIFY, COMPLETE }

    static final class InstallationPlan {
        private final ScsiBlockDevice device;
        private final InstallationConfiguration configuration;
        private final InstallationAssets assets;
        private final long[] metadata;
        private final byte[] diskUuid;
        byte[] diskUuid() { return diskUuid.clone(); }
        final long diskSectors, dataStart, dataSectors, efiStart, efiSectors, reservedTailSectors;
        private InstallationPlan(ScsiBlockDevice device, InstallationConfiguration configuration,
                                 InstallationAssets assets,long[] metadata,byte[] uuid) throws IOException {
            this.device=device;this.configuration=configuration;this.assets=assets;
            this.metadata=metadata.clone();
            this.diskUuid=checkedUuid(uuid);
            if (!java.security.MessageDigest.isEqual(configuration.diskUuid,this.diskUuid))
                throw new IOException("Installation UUID mismatch");
            diskSectors=metadata[0];dataStart=metadata[3];dataSectors=metadata[4];
            efiStart=metadata[5];efiSectors=metadata[6];reservedTailSectors=metadata[7];
            long limit=diskSectors-(configuration.style==PartitionStyle.GPT?33:0);
            if (metadata[18]!=1 || diskSectors!=device.getBlockCount()
                    || metadata[1]!=(configuration.style==PartitionStyle.GPT?2:1)
                    || metadata[2]!=(configuration.efiSystemType?1:0)
                    || dataStart!=2048 || dataSectors<=0 || dataStart>=limit
                    || dataSectors>limit-dataStart || efiStart!=dataStart+dataSectors
                    || efiStart>=limit || efiSectors!=65536 || efiSectors>limit-efiStart
                    || reservedTailSectors!=limit-efiStart-efiSectors
                    || reservedTailSectors<configuration.reservedSectors
                    || metadata[8]!=dataStart || metadata[9]!=dataSectors)
                throw new IOException("Invalid native installation plan");
        }
    }

    static final class InstallationFailure extends IOException {
        final int nativeStatus;
        final InstallationStage stage;
        final boolean destructiveStarted;
        InstallationFailure(int status,int stage,boolean destructiveStarted,Throwable cause) {
            super("Native installation failed: "+status
                    +(destructiveStarted?"; disk contents may have changed":""),cause);
            this.nativeStatus=status;
            this.stage=stage>=0 && stage<InstallationStage.values().length
                    ?InstallationStage.values()[stage]:null;
            this.destructiveStarted=destructiveStarted;
        }
    }

    private static void checkOperationDevice(ScsiBlockDevice device) throws IOException {
        Objects.requireNonNull(device,"device");
        if (device.getBlockSize()!=512 || device.getBlockCount()<=0)
            throw new IllegalArgumentException("Unsupported disk geometry");
        if (!AVAILABLE) throw new IOException("Native Ventoy library unavailable");
    }

    /** Internal only; caller holds exclusive device lease throughout planning and execution. */
    static InstallationPlan preflightInstall(ScsiBlockDevice device,
            InstallationConfiguration config,InstallationAssets assets,
            OperationListener listener) throws IOException {
        checkOperationDevice(device);
        Objects.requireNonNull(config,"configuration");Objects.requireNonNull(assets,"assets");
        NativeListener callbacks=new NativeListener(listener);
        if (callbacks.isCancelled()) throw new IOException("Installation cancelled");
        long[] metadata=new long[19];
        byte[] uuid=new byte[16];
        int rc;
        try {
            rc=preflightInstallWithIdentityNative(device,callbacks,config.encode(assets),config.label.toCharArray(),
                    assets.mbr,assets.core,assets.efi,assets.digest,config.guids,metadata,config.diskUuid(),uuid);
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("Native installation preflight unavailable",e);
        }
        if (rc!=0) throw new InstallationFailure(rc,0,false,null);
        if (callbacks.isCancelled()) throw new IOException("Installation cancelled");
        return new InstallationPlan(device,config,assets,metadata,uuid);
    }

    /** Internal only. Authorization must come from explicit user confirmation
     * of this plan and physical device; no automatic retries. */
    static void install(ScsiBlockDevice device,InstallationPlan plan,boolean authorized,
                        OperationListener listener) throws IOException {
        if (!authorized) throw new SecurityException("Installation authorization required");
        checkOperationDevice(device);Objects.requireNonNull(plan,"plan");
        if (plan.device!=device || plan.diskSectors!=device.getBlockCount())
            throw new IllegalArgumentException("Installation plan device mismatch");
        NativeListener callbacks=new NativeListener(listener);
        if (callbacks.isCancelled()) throw new IOException("Installation cancelled");
        InstallationConfiguration c=plan.configuration;
        InstallationAssets a=plan.assets;
        int[] result={-1,0,0};
        int rc;
        try {
            rc=installWithIdentityNative(device,callbacks,c.encode(a),c.label.toCharArray(),
                    a.mbr,a.core,a.efi,a.digest,c.guids,plan.metadata.clone(),c.diskUuid(),plan.diskUuid(),true,result);
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("Native installation binding unavailable",e);
        } catch (IOException | RuntimeException e) {
            throw new InstallationFailure(result[1]!=0?result[1]:-5,result[0],
                    result[0]<0 || result[2]!=0,e);
        }
        if (rc!=0 || result[1]!=0 || result[0]!=InstallationStage.COMPLETE.ordinal())
            throw new InstallationFailure(rc!=0?rc:result[1]!=0?result[1]:-5,
                    result[0],result[0]<0 || result[2]!=0,null);
    }

    private static native int preflightInstallNative(ScsiBlockDevice device,
            OperationListener listener,long[] config,char[] label,byte[] mbr,byte[] core,
            byte[] efi,byte[] digest,byte[] guids,long[] plan) throws IOException;
    private static native int installNative(ScsiBlockDevice device,
            OperationListener listener,long[] config,char[] label,byte[] mbr,byte[] core,
            byte[] efi,byte[] digest,byte[] guids,long[] plan,boolean authorized,int[] result)
            throws IOException;

    static final class UpdateConfiguration {
        final String targetVersion;
        final boolean secureBoot;
        UpdateConfiguration(String targetVersion, boolean secureBoot) {
            if (targetVersion == null || !targetVersion.matches("[0-9][A-Za-z0-9._-]{0,62}"))
                throw new IllegalArgumentException("Invalid target Ventoy version");
            this.targetVersion=targetVersion;
            this.secureBoot=secureBoot;
        }
    }

    enum UpdateStage { PREFLIGHT, EFI, BOOTLOADER, VERIFY, COMPLETE }

    static final class UpdatePlan {
        private final ScsiBlockDevice device;
        private final UpdateConfiguration configuration;
        private final InstallationAssets assets;
        private final long[] metadata;
        private final String[] versions;
        private final byte[] digest;
        private final byte[] diskUuid;
        byte[] diskUuid() { return diskUuid.clone(); }
        final InstallationInfo installed;
        final long diskSectors;
        final boolean efiSystemType;
        final String targetVersion;
        final boolean targetSecureBoot;

        private UpdatePlan(ScsiBlockDevice device, UpdateConfiguration configuration,
                InstallationAssets assets, long[] metadata, String[] versions, byte[] digest, byte[] uuid)
                throws IOException {
            this.device=device;
            this.configuration=configuration;
            this.assets=assets;
            this.metadata=metadata.clone();
            this.versions=versions.clone();
            this.digest=digest.clone();
            this.diskUuid=checkedUuid(uuid);
            diskSectors=metadata[0];
            targetVersion=configuration.targetVersion;
            targetSecureBoot=configuration.secureBoot;
            efiSystemType=metadata[2]==1;
            if (metadata[10]!=1 || metadata[11]!=0 || diskSectors!=device.getBlockCount()
                    || diskSectors<=0 || (metadata[2]!=0 && metadata[2]!=1)
                    || metadata[9]!=(targetSecureBoot?1:0)
                    || !targetVersion.equals(versions[1])
                    || !java.security.MessageDigest.isEqual(assets.digest,digest))
                throw new IOException("Invalid native update plan");
            installed=new InstallationInfo(versions[0],new long[]{
                    metadata[1],metadata[3],metadata[4],metadata[5],
                    metadata[6],metadata[7],metadata[8]},diskSectors);
            if (installed.secureBoot==SecureBootStatus.UNKNOWN)
                throw new IOException("Unknown installed Secure Boot configuration");
        }
    }

    static final class UpdateFailure extends IOException {
        final int nativeStatus;
        final UpdateStage stage;
        final boolean destructiveStarted;
        UpdateFailure(int status,int stage,boolean destructiveStarted,Throwable cause) {
            super("Native update failed: "+status
                    +(destructiveStarted?"; disk contents may have changed":""),cause);
            this.nativeStatus=status;
            this.stage=stage>=0 && stage<UpdateStage.values().length
                    ?UpdateStage.values()[stage]:null;
            this.destructiveStarted=destructiveStarted;
        }
    }

    /** Read-only planning. Caller retains exclusive access to the same physical device. */
    static UpdatePlan preflightUpdate(ScsiBlockDevice device,UpdateConfiguration config,
            InstallationAssets assets,OperationListener listener) throws IOException {
        checkOperationDevice(device);
        Objects.requireNonNull(config,"configuration");
        Objects.requireNonNull(assets,"assets");
        NativeListener callbacks=new NativeListener(listener);
        if (callbacks.isCancelled()) throw new IOException("Update cancelled");
        long[] metadata=new long[12];
        String[] versions=new String[2];
        byte[] digest=new byte[32];
        byte[] uuid=new byte[16];
        int rc;
        try {
            rc=preflightUpdateWithIdentityNative(device,callbacks,config.targetVersion,assets.coreStart,
                    config.secureBoot?1:0,assets.mbr,assets.core,assets.efi,assets.digest,
                    metadata,versions,digest,uuid);
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("Native update preflight unavailable",e);
        }
        if (rc!=0) throw new UpdateFailure(rc,0,false,null);
        if (callbacks.isCancelled()) throw new IOException("Update cancelled");
        return new UpdatePlan(device,config,assets,metadata,versions,digest,uuid);
    }

    /** Internal only. Explicit user authorization must refer to this plan.
     * Native preflight rechecks geometry, versions, Secure Boot and EFI digest.
     * No automatic retry or rollback is performed. */
    static void update(ScsiBlockDevice device,UpdatePlan plan,boolean authorized,
            OperationListener listener) throws IOException {
        if (!authorized) throw new SecurityException("Update authorization required");
        checkOperationDevice(device);
        Objects.requireNonNull(plan,"plan");
        if (plan.device!=device || plan.diskSectors!=device.getBlockCount())
            throw new IllegalArgumentException("Update plan device mismatch");
        NativeListener callbacks=new NativeListener(listener);
        if (callbacks.isCancelled()) throw new IOException("Update cancelled");
        InstallationAssets a=plan.assets;
        UpdateConfiguration c=plan.configuration;
        int[] result={-1,0,0};
        int rc;
        try {
            rc=updateWithIdentityNative(device,callbacks,c.targetVersion,a.coreStart,c.secureBoot?1:0,
                    a.mbr,a.core,a.efi,a.digest,plan.metadata.clone(),plan.versions.clone(),
                    plan.digest.clone(),plan.diskUuid(),true,result);
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("Native update binding unavailable",e);
        } catch (IOException | RuntimeException e) {
            throw new UpdateFailure(result[1]!=0?result[1]:-5,result[0],
                    result[0]<0 || result[2]!=0,e);
        }
        if (rc!=0 || result[1]!=0 || result[0]!=UpdateStage.COMPLETE.ordinal())
            throw new UpdateFailure(rc!=0?rc:result[1]!=0?result[1]:-5,
                    result[0],result[0]<0 || result[2]!=0,null);
    }

    private static native int preflightUpdateNative(ScsiBlockDevice device,
            OperationListener listener,String version,long coreStart,int secure,
            byte[] mbr,byte[] core,byte[] efi,byte[] digest,long[] plan,
            String[] versions,byte[] planDigest) throws IOException;

    private static native int updateNative(ScsiBlockDevice device,
            OperationListener listener,String version,long coreStart,int secure,
            byte[] mbr,byte[] core,byte[] efi,byte[] digest,long[] plan,
            String[] versions,byte[] planDigest,boolean authorized,int[] result)
            throws IOException;

    private static native int preflightInstallWithIdentityNative(ScsiBlockDevice device,
            OperationListener listener,long[] config,char[] label,byte[] mbr,byte[] core,
            byte[] efi,byte[] digest,byte[] guids,long[] plan,byte[] uuid,byte[] planUuid)
            throws IOException;
    private static native int installWithIdentityNative(ScsiBlockDevice device,
            OperationListener listener,long[] config,char[] label,byte[] mbr,byte[] core,
            byte[] efi,byte[] digest,byte[] guids,long[] plan,byte[] uuid,byte[] planUuid,
            boolean authorized,int[] result) throws IOException;
    private static native int preflightUpdateWithIdentityNative(ScsiBlockDevice device,
            OperationListener listener,String version,long coreStart,int secure,
            byte[] mbr,byte[] core,byte[] efi,byte[] digest,long[] plan,
            String[] versions,byte[] planDigest,byte[] planUuid) throws IOException;
    private static native int updateWithIdentityNative(ScsiBlockDevice device,
            OperationListener listener,String version,long coreStart,int secure,
            byte[] mbr,byte[] core,byte[] efi,byte[] digest,long[] plan,
            String[] versions,byte[] planDigest,byte[] planUuid,boolean authorized,int[] result)
            throws IOException;
}
