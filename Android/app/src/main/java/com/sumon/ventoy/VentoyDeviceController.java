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
    }

    private final UsbManager manager;
    private final UsbDeviceManager devices;
    private final UsbPermissionManager permissions;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private boolean busy;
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
                        try (UsbMassStorageTransport transport = new UsbMassStorageTransport(manager, selected)) {
                            result = VentoyDeviceInspector.inspect(new ScsiBlockDevice(transport));
                        }
                        main.post(() -> {
                            if (closed) return;
                            busy = false;
                            inspection = null;
                            if (!devices.hasPermission(selected)) callback.onError("USB device disconnected or permission lost");
                            else callback.onSuccess(result);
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

    private boolean isAttached(UsbDevice device) {
        return device.equals(manager.getDeviceList().get(device.getDeviceName()));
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
