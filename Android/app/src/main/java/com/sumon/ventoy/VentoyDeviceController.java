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
        manager = context.getSystemService(UsbManager.class);
        devices = new UsbDeviceManager(context);
        permissions = new UsbPermissionManager(context);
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
                            if (result.status == VentoyDeviceInspector.Status.POSSIBLE_VENTOY) {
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
