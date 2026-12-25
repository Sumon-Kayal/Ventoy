package com.sumon.ventoy;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.List;

public final class VentoyDeviceController implements AutoCloseable {
    public interface Callback {
        void onSuccess(VentoyDeviceInspector.Result result);
        void onError(String message);

        /** Native metadata is optional; the legacy result remains heuristic.
         * A warning means native identification was not completed.
         */
        default void onInspection(VentoyDeviceInspector.Result result,
                                  NativeVentoyBridge.InstallationInfo metadata,
                                  String warning) {
            onSuccess(result);
        }
    }

    private final android.content.res.AssetManager runtimeAssets;
    private static final boolean NATIVE_PRODUCTION_ENABLED = false;
    private NativeApproval pendingNative;
    private final NativeDependencies nativeDependencies;
    private final boolean simulatedExecution;
    private final UsbManager manager;
    private final UsbDeviceManager devices;
    private final UsbPermissionManager permissions;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private boolean busy;
    private volatile boolean cancelInstall;
    private volatile Thread installThread;
    private boolean installing;
    private java.util.concurrent.Future<?> inspection;

    public VentoyDeviceController(Context context) {
        this(context,null);
    }

    // Package-private simulation constructor. Injected dependencies never receive
    // a production transport or production execution authorization.
    VentoyDeviceController(Context context, NativeDependencies simulation) {
        runtimeAssets = context.getAssets();
        manager = context.getSystemService(UsbManager.class);
        devices = new UsbDeviceManager(context);
        permissions = new UsbPermissionManager(context);
        simulatedExecution=simulation!=null;
        nativeDependencies=simulation==null?new RealNativeDependencies():simulation;
    }

    public List<UsbDevice> listDevices() {
        return devices.listSupportedDevices();
    }

    // Public lifecycle and inspection methods must be called on the main thread.
    public void inspect(UsbDevice device, Callback callback) {
        java.util.Objects.requireNonNull(device);
        java.util.Objects.requireNonNull(callback);
        if (closed || busy) {
            callback.onError("Controller unavailable or busy");
            return;
        }
        if (!isAttached(device)) {
            callback.onError("USB device disconnected");
            return;
        }
        busy = true;
        try {
            permissions.request(device, (selected, granted) -> {
                if (closed) return;
                if (!granted) {
                    busy = false;
                    callback.onError(isAttached(selected) ? "USB permission denied or timed out" : "USB device disconnected");
                    return;
                }
                inspection = worker.submit(() -> {
                    try {
                        if (closed || Thread.currentThread().isInterrupted()) return;
                        if (!devices.hasPermission(selected)) throw new java.io.IOException("USB device disconnected or permission lost");
                        VentoyDeviceInspector.Result result;
                        NativeVentoyBridge.InstallationInfo nativeInfo = null;
                        String nativeWarning = null;
                        try (UsbOperationLease lease = new UsbOperationLease();
                             UsbMassStorageTransport transport = openAvailableTransport(selected, false)) {
                            ScsiBlockDevice disk = new ScsiBlockDevice(transport);
                            result = VentoyDeviceInspector.inspect(disk);
                            if (result.status == VentoyDeviceInspector.Status.POSSIBLE_VENTOY && disk.getBlockSize() != 512) {
                                nativeWarning = "Native Ventoy identification requires 512-byte logical sectors; heuristic detection only";
                            } else if (result.status == VentoyDeviceInspector.Status.POSSIBLE_VENTOY) {
                                try {
                                    nativeInfo = NativeVentoyBridge.inspect(disk);
                                } catch (java.io.IOException failure) {
                                    if (closed || Thread.currentThread().isInterrupted()
                                            || !isAttached(selected) || !devices.hasPermission(selected))
                                        throw failure;
                                    nativeWarning = failure.getMessage() == null
                                            ? "Native Ventoy identification failed" : failure.getMessage();
                                }
                            }
                            if (closed || Thread.currentThread().isInterrupted())
                                throw new java.io.IOException("USB inspection cancelled");
                        }
                        final NativeVentoyBridge.InstallationInfo metadata = nativeInfo;
                        final String warning = nativeWarning;
                        main.post(() -> {
                            if (closed) return;
                            busy = false;
                            inspection = null;
                            if (!isAttached(selected) || !devices.hasPermission(selected))
                                callback.onError("USB device disconnected or permission lost");
                            else callback.onInspection(result, metadata, warning);
                        });
                    } catch (Exception e) {
                        main.post(() -> {
                            if (closed) return;
                            busy = false;
                            inspection = null;
                            callback.onError(!isAttached(selected) ? "USB device disconnected"
                                    : e.getMessage() == null ? "USB inspection failed" : e.getMessage());
                        });
                    }
                });
            });
        } catch (RuntimeException e) {
            busy = false;
            callback.onError(e.getMessage() == null ? "Permission request failed" : e.getMessage());
        }
    }

    interface WriteCallback {
        void onSuccess();
        void onError(String message);
    }

    // Internal entry point only. The caller must obtain explicit destructive-write
    // confirmation for this device and range before invoking it on the main thread.
    void writeVerified(UsbDevice device, long first, int count, byte[] source,
                       boolean confirmed, WriteCallback callback) {
        java.util.Objects.requireNonNull(device);
        java.util.Objects.requireNonNull(callback);
        if (!confirmed || closed || busy || !isAttached(device)
                || !devices.hasPermission(device)) {
            callback.onError("Write not authorized or device unavailable");
            return;
        }
        if (source == null || first < 0 || count <= 0) {
            callback.onError("Invalid write request");
            return;
        }
        final byte[] payload = source.clone();
        busy = true;
        try {
            inspection = worker.submit(() -> {
                String error = null;
                try {
                    if (closed || Thread.currentThread().isInterrupted()
                            || !isAttached(device) || !devices.hasPermission(device))
                        throw new java.io.IOException("USB device unavailable");
                    try (UsbOperationLease lease = new UsbOperationLease();
                         UsbMassStorageTransport transport =
                                 openAvailableTransport(device, true)) {
                        ScsiBlockDevice disk = new ScsiBlockDevice(transport);
                        if ((long) count * disk.getBlockSize() != payload.length)
                            throw new java.io.IOException("Write payload size mismatch");
                        disk.writeBlocksVerified(first, count, payload, 0);
                    }
                } catch (Exception e) {
                    error = e.getMessage() == null ? "USB write failed" : e.getMessage();
                }
                final String failure = error;
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    inspection = null;
                    if (failure != null) callback.onError(failure);
                    else if (!isAttached(device) || !devices.hasPermission(device))
                        callback.onError("USB device disconnected or permission lost after write");
                    else callback.onSuccess();
                });
            });
        } catch (RuntimeException e) {
            busy = false;
            callback.onError("Cannot schedule USB write");
        }
    }

    interface InstallCallback extends WriteCallback {
        void onProgress(String stage);
    }

    // Main-thread entry point. Permission and explicit device confirmation are required.
    void install(UsbDevice device, long confirmedCapacityBytes, VentoyDiskLayout.Scheme scheme, long reserveMiB,
                 VentoyAssets assets, byte[] bootHash, byte[] coreHash, byte[] efiHash,
                 byte[] upcase, boolean efiSystemType, boolean confirmed,
                 InstallCallback callback) {
        java.util.Objects.requireNonNull(callback);
        if (!confirmed || closed || busy || device == null || !isAttached(device)
                || !devices.hasPermission(device)) {
            callback.onError("Installation not authorized or device unavailable");
            return;
        }
        if (confirmedCapacityBytes <= 0 || assets == null || scheme == null || bootHash == null || coreHash == null
                || efiHash == null || upcase == null) {
            callback.onError("Missing installation assets");
            return;
        }
        byte[] b = bootHash.clone(), c = coreHash.clone(), e = efiHash.clone(), u = upcase.clone();
        busy = true;
        installing = true;
        cancelInstall = false;
        try {
            inspection = worker.submit(() -> {
                installThread = Thread.currentThread();
                String error = null;
                try {
                    if (closed || cancelInstall || Thread.currentThread().isInterrupted()
                            || !isAttached(device) || !devices.hasPermission(device))
                        throw new java.io.IOException("USB device unavailable");
                    try (UsbOperationLease lease = new UsbOperationLease();
                         UsbMassStorageTransport transport = openInstallTransport(device)) {
                        ScsiBlockDevice disk = new ScsiBlockDevice(transport);
                        if (disk.getBlockSize() != 512 || confirmedCapacityBytes % 512 != 0
                                || disk.getBlockCount() != confirmedCapacityBytes / 512)
                            throw new java.io.IOException("Disk geometry changed; inspect and confirm again");
                        VentoyInstaller.install(disk, scheme,
                                reserveMiB, assets, b, c, e, u, efiSystemType, true,
                                stage -> main.post(() -> {
                                    if (!closed) callback.onProgress(stage);
                                }));
                    }
                } catch (Exception ex) {
                    error = ex.getMessage() == null ? "Installation failed" : ex.getMessage();
                }
                finally {
                    installThread = null;
                }
                final String failure = error;
                main.post(() -> {
                    if (closed) return;
                    busy = false;
                    installing = false;
                    inspection = null;
                    if (failure != null) callback.onError(failure);
                    else if (cancelInstall)
                        callback.onError("Cancellation requested; installation may have completed. Inspect disk before reuse.");
                    else if (!isAttached(device) || !devices.hasPermission(device))
                        callback.onError("USB disconnected after installation");
                    else callback.onSuccess();
                });
            });
        } catch (RuntimeException ex) {
            busy = false;
            installing = false;
            callback.onError("Cannot schedule installation");
        }
    }

    // Internal qualification interface only. No public UI can activate writes.
    enum NativeFailureReason {
        UNAVAILABLE, CONFIRMATION_REJECTED, CONFIRMATION_EXPIRED, CANCELLED,
        DISCONNECTED, PERMISSION_LOST, ASSET_AUTHENTICATION, PREFLIGHT,
        EXECUTION, PARTIAL_FAILURE, CLEANUP, PRODUCTION_DISABLED
    }

    static final class NativeOperationFailure extends java.io.IOException {
        final NativeFailureReason reason;
        NativeOperationFailure(NativeFailureReason reason,String message,Throwable cause){
            super(message,cause);this.reason=reason;
        }
    }

    interface NativeCallback {
        void onPlan(NativeApproval approval);
        void onProgress(String stage);
        void onSuccess();
        void onFailure(String message, boolean destructiveStarted);
        default void onFailure(NativeFailureReason reason,String message,boolean destructiveStarted){
            onFailure(message,destructiveStarted);
        }
    }

    interface NativeSession extends AutoCloseable {
        NativeApproval preflight(UsbDevice device,
                NativeVentoyBridge.InstallationConfiguration config, boolean secureBoot,
                NativeVentoyBridge.OperationListener listener) throws Exception;
        void execute(NativeApproval approval, NativeVentoyBridge.OperationListener listener)
                throws Exception;
        @Override void close() throws Exception;
    }

    interface NativeDependencies {
        boolean available();
        boolean attached(UsbDevice device);
        default NativeFailureReason unavailableReason(UsbDevice device){return NativeFailureReason.DISCONNECTED;}
        AutoCloseable acquireLease() throws Exception;
        NativeSession open(UsbDevice device) throws Exception;
        default long nowMillis(){return android.os.SystemClock.elapsedRealtime();}
        default long confirmationMillis(){return 60000;}
        default boolean awaitDecision(java.util.concurrent.CountDownLatch decision,long millis)
                throws InterruptedException {
            return decision.await(millis,java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    private final class RealNativeDependencies implements NativeDependencies {
        public boolean available(){return VentoyAssetManager.hasAvailableAssets(runtimeAssets);}
        public boolean attached(UsbDevice device){
            return isAttached(device) && devices.hasPermission(device);
        }
        public NativeFailureReason unavailableReason(UsbDevice device){
            return isAttached(device)?NativeFailureReason.PERMISSION_LOST:NativeFailureReason.DISCONNECTED;
        }
        public AutoCloseable acquireLease() throws Exception {return new UsbOperationLease();}
        public NativeSession open(UsbDevice device) throws Exception {
            VentoyAssetManager assets;
            try {assets=VentoyAssetManager.fromBuildConfig(runtimeAssets);}
            catch(java.io.InterruptedIOException e){throw e;}
            catch(java.io.IOException e){throw new NativeOperationFailure(NativeFailureReason.ASSET_AUTHENTICATION,e.getMessage(),e);}
            UsbMassStorageTransport transport=openAvailableTransport(device,true);
            return new NativeSession() {
                private ScsiBlockDevice disk;
                private NativeApproval preparedApproval;
                public NativeApproval preflight(UsbDevice selected,
                        NativeVentoyBridge.InstallationConfiguration config,boolean secureBoot,
                        NativeVentoyBridge.OperationListener listener) throws Exception {
                    disk=new ScsiBlockDevice(transport);
                    NativeVentoyBridge.PartitionStyle style=config==null?
                            NativeVentoyBridge.inspect(disk).partitionStyle:config.style;
                    VentoyAssetManager.PreparedAssets prepared;
                    try {prepared=assets.prepare(style,secureBoot,listener);}
                    catch(java.io.InterruptedIOException e){throw e;}
            catch(java.io.IOException e){throw new NativeOperationFailure(NativeFailureReason.ASSET_AUTHENTICATION,e.getMessage(),e);}
                    NativeVentoyBridge.InstallationPlan installPlan=config==null?null:
                            NativeVentoyBridge.preflightInstall(disk,config,prepared.nativeAssets,listener);
                    NativeVentoyBridge.UpdatePlan updatePlan=config!=null?null:
                            NativeVentoyBridge.preflightUpdate(disk,
                                new NativeVentoyBridge.UpdateConfiguration(prepared.version,secureBoot),
                                prepared.nativeAssets,listener);
                    preparedApproval=new NativeApproval(selected,installPlan,updatePlan,prepared.version);
                    return preparedApproval;
                }
                public void execute(NativeApproval approval,NativeVentoyBridge.OperationListener listener)
                        throws Exception {
                    if(!NATIVE_PRODUCTION_ENABLED || approval!=preparedApproval || !approval.approved)
                        throw new SecurityException("Production native execution disabled or unauthorized");
                    if(approval.installation!=null)
                        NativeVentoyBridge.install(disk,approval.installation,true,listener);
                    else NativeVentoyBridge.update(disk,approval.update,true,listener);
                }
                public void close() throws Exception {transport.close();}
            };
        }
    }

    static final class NativeApproval {
        final UsbDevice device;
        final NativeVentoyBridge.InstallationPlan installation;
        final NativeVentoyBridge.UpdatePlan update;
        final String targetVersion;
        private final java.util.concurrent.CountDownLatch decision =
                new java.util.concurrent.CountDownLatch(1);
        private volatile boolean approved;
        private volatile NativeFailureReason rejection;
        private volatile long deadline=Long.MAX_VALUE;
        private volatile RuntimeException callbackFailure;
        NativeApproval(UsbDevice device, NativeVentoyBridge.InstallationPlan installation,
                NativeVentoyBridge.UpdatePlan update, String targetVersion) {
            this.device=device;this.installation=installation;this.update=update;
            this.targetVersion=targetVersion;
        }
    }

    long remainingConfirmationMillis(NativeApproval approval) {
        if (approval == null || approval != pendingNative) return 0;
        return Math.max(0L, approval.deadline - nativeDependencies.nowMillis());
    }

    // Library availability is established by successful native preflight,
    // not merely by the presence of a shared library or asset manifest.
    boolean nativeAssetsAvailable() {
        return nativeDependencies.available();
    }

    void prepareNativeInstall(UsbDevice device,
            NativeVentoyBridge.InstallationConfiguration configuration,
            NativeCallback callback) {
        java.util.Objects.requireNonNull(configuration);
        startNative(device,configuration,configuration.secureBoot,callback);
    }

    void prepareNativeUpdate(UsbDevice device, boolean secureBoot, NativeCallback callback) {
        startNative(device,null,secureBoot,callback);
    }

    // Main-thread only. Approval is single-use and must refer to the exact
    // plan produced on the still-open, exclusively leased transport.
    boolean approveNative(NativeApproval approval, boolean confirmed) {
        if (approval==null || approval!=pendingNative) return false;
        pendingNative=null;
        approval.approved=confirmed && (simulatedExecution || NATIVE_PRODUCTION_ENABLED) && !closed &&
                !cancelInstall && nativeDependencies.nowMillis()<approval.deadline &&
                nativeDependencies.attached(approval.device);
        if(!approval.approved) approval.rejection=closed || cancelInstall?NativeFailureReason.CANCELLED:
                nativeDependencies.nowMillis()>=approval.deadline?NativeFailureReason.CONFIRMATION_EXPIRED:
                !nativeDependencies.attached(approval.device)?nativeDependencies.unavailableReason(approval.device):
                !confirmed?NativeFailureReason.CONFIRMATION_REJECTED:NativeFailureReason.PRODUCTION_DISABLED;
        approval.decision.countDown();
        return approval.approved;
    }

    private void startNative(UsbDevice device,
            NativeVentoyBridge.InstallationConfiguration config,
            boolean secureBoot, NativeCallback callback) {
        java.util.Objects.requireNonNull(callback);
        if (closed || busy || !nativeDependencies.attached(device)) {
            callback.onFailure(closed || busy?NativeFailureReason.UNAVAILABLE:nativeDependencies.unavailableReason(device),
                    "USB device unavailable or controller busy",false);
            return;
        }
        busy=true;installing=true;cancelInstall=false;
        try {
            inspection=worker.submit(() -> {
                installThread=Thread.currentThread();
                String error=null;
                boolean destructive=false;
                NativeFailureReason reason=NativeFailureReason.PREFLIGHT;
                NativeVentoyBridge.OperationListener listener=new NativeVentoyBridge.OperationListener() {
                    public boolean isCancelled() {
                        return closed || cancelInstall || Thread.currentThread().isInterrupted()
                                || !nativeDependencies.attached(device);
                    }
                    public void onProgress(int stage) {
                        String name=config==null?NativeVentoyBridge.UpdateStage.values()[stage].name():
                                NativeVentoyBridge.InstallationStage.values()[stage].name();
                        main.post(() -> {if(!closed) callback.onProgress(name);});
                    }
                };
                try {
                    if(listener.isCancelled()) throw new java.io.IOException("Operation cancelled");
                    try (AutoCloseable lease=nativeDependencies.acquireLease();
                         NativeSession session=nativeDependencies.open(device)) {
                        NativeApproval approval=session.preflight(device,config,secureBoot,listener);
                        if(approval==null || approval.device!=device || listener.isCancelled())
                            throw new java.io.IOException("Invalid or cancelled native plan");
                        long timeout=nativeDependencies.confirmationMillis();
                        if(timeout<=0 || timeout>60000) throw new java.io.IOException("Invalid confirmation timeout");
                        long deadline=nativeDependencies.nowMillis()+timeout;
                        approval.deadline=deadline;
                        main.post(() -> {
                            if(closed || cancelInstall || !nativeDependencies.attached(device) || nativeDependencies.nowMillis()>=deadline || approval.decision.getCount()==0) {approval.decision.countDown();return;}
                            pendingNative=approval;
                            try {callback.onPlan(approval);}
                            catch(RuntimeException failure) {
                                approval.callbackFailure=failure;
                                approveNative(approval,false);
                            }
                        });
                        while(!listener.isCancelled() &&
                                nativeDependencies.nowMillis()<deadline &&
                                !nativeDependencies.awaitDecision(approval.decision,250)) {
                            // Keep the same transport and lease; never reopen an approved plan.
                        }
                        if(approval.callbackFailure!=null)
                            throw new java.io.IOException("Native confirmation callback failed",approval.callbackFailure);
                        if(listener.isCancelled() || !approval.approved || !(simulatedExecution || NATIVE_PRODUCTION_ENABLED) ||
                                nativeDependencies.nowMillis()>=deadline) {
                            NativeFailureReason denied=closed || cancelInstall || Thread.currentThread().isInterrupted()?
                                    NativeFailureReason.CANCELLED:!nativeDependencies.attached(device)?
                                    nativeDependencies.unavailableReason(device):nativeDependencies.nowMillis()>=deadline?
                                    NativeFailureReason.CONFIRMATION_EXPIRED:approval.rejection!=null?approval.rejection:
                                    NativeFailureReason.PRODUCTION_DISABLED;
                            throw new NativeOperationFailure(denied,"Native operation not authorized, cancelled or expired",null);
                        }
                        reason=NativeFailureReason.EXECUTION;
                        destructive=true; // Conservative if execution fails outside typed native errors.
                        session.execute(approval,listener);
                        if(listener.isCancelled())
                            throw new java.io.IOException("Device unavailable after operation; inspect before reuse");
                        reason=NativeFailureReason.CLEANUP;
                    }
                } catch(NativeVentoyBridge.InstallationFailure e) {
                    destructive=e.destructiveStarted;error=e.getMessage()+" (stage: "+e.stage+")";
                    reason=destructive?NativeFailureReason.PARTIAL_FAILURE:reason;
                } catch(NativeVentoyBridge.UpdateFailure e) {
                    destructive=e.destructiveStarted;error=e.getMessage()+" (stage: "+e.stage+")";
                    reason=destructive?NativeFailureReason.PARTIAL_FAILURE:reason;
                } catch(Exception e) {
                    error=e.getMessage()==null?"Native operation failed":e.getMessage();
                    if(e instanceof NativeOperationFailure) reason=((NativeOperationFailure)e).reason;
                    else if(destructive && reason!=NativeFailureReason.CLEANUP) reason=NativeFailureReason.PARTIAL_FAILURE;
                    if(reason!=NativeFailureReason.CLEANUP && reason!=NativeFailureReason.PARTIAL_FAILURE
                            && reason!=NativeFailureReason.ASSET_AUTHENTICATION){
                        if(closed || cancelInstall || e instanceof InterruptedException) reason=NativeFailureReason.CANCELLED;
                        else if(!nativeDependencies.attached(device)) reason=nativeDependencies.unavailableReason(device);
                    }
                    if(e.getSuppressed().length>0) error+="; resource cleanup also failed";
                } finally {installThread=null;}
                final String failure=error;
                final NativeFailureReason failureReason=reason;
                final boolean changed=destructive;
                main.post(() -> {
                    pendingNative=null;busy=false;installing=false;inspection=null;
                    if(closed) return;
                    if(failure!=null) callback.onFailure(failureReason,failure,changed);
                    else callback.onSuccess();
                });
            });
        } catch(RuntimeException e) {
            pendingNative=null;inspection=null;busy=false;installing=false;
            callback.onFailure(NativeFailureReason.UNAVAILABLE,"Cannot schedule native operation",false);
        }
    }

    private UsbMassStorageTransport openAvailableTransport(UsbDevice device, boolean writable)
            throws java.io.IOException {
        if (closed || Thread.currentThread().isInterrupted()
                || !isAttached(device) || !devices.hasPermission(device))
            throw new java.io.IOException("USB operation cancelled or device unavailable");
        return new UsbMassStorageTransport(manager, device, writable);
    }

    private UsbMassStorageTransport openInstallTransport(UsbDevice device) throws java.io.IOException {
        if (closed || cancelInstall || Thread.currentThread().isInterrupted()
                || !isAttached(device) || !devices.hasPermission(device))
            throw new java.io.IOException("Installation cancelled or USB device unavailable");
        return new UsbMassStorageTransport(manager, device, true);
    }

    // Keep the controller busy until the worker has actually closed the transport.
    void cancelInstallation() {
        if (!installing) return;
        cancelInstall = true;
        if (pendingNative != null) approveNative(pendingNative,false);
        Thread running = installThread;
        if (running != null) running.interrupt();
    }

    private boolean isAttached(UsbDevice device) {
        if (device == null || manager == null) return false;
        UsbDevice current = manager.getDeviceList().get(device.getDeviceName());
        if (current == null || !device.equals(current)
                || device.getDeviceId() != current.getDeviceId()
                || device.getVendorId() != current.getVendorId()
                || device.getProductId() != current.getProductId()
                || device.getDeviceClass() != current.getDeviceClass()
                || device.getDeviceSubclass() != current.getDeviceSubclass()
                || device.getDeviceProtocol() != current.getDeviceProtocol()
                || device.getConfigurationCount() != current.getConfigurationCount()
                || device.getInterfaceCount() != current.getInterfaceCount()) return false;
        if (manager.hasPermission(device) && manager.hasPermission(current)) {
            try {
                if (!java.util.Objects.equals(device.getSerialNumber(), current.getSerialNumber()))
                    return false;
            } catch (SecurityException e) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (pendingNative != null) approveNative(pendingNative,false);
        try {
            permissions.close();
        } finally {
            if (inspection != null) inspection.cancel(true);
            inspection = null;
            busy = false;
            worker.shutdownNow();
        }
    }
}
