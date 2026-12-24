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
    private boolean closed, busy;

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
        busy = true;
        try {
            permissions.request(device, (selected, granted) -> {
                if (closed) return;
                if (!granted) {
                    busy = false;
                    callback.onError("USB permission denied");
                    return;
                }
                worker.execute(() -> {
                    try (UsbMassStorageTransport transport = new UsbMassStorageTransport(manager, selected)) {
                        VentoyDeviceInspector.Result result = VentoyDeviceInspector.inspect(new ScsiBlockDevice(transport));
                        main.post(() -> {
                            if (closed) return;
                            busy = false;
                            callback.onSuccess(result);
                        });
                    } catch (Exception e) {
                        main.post(() -> {
                            if (closed) return;
                            busy = false;
                            callback.onError(e.getMessage() == null ? "USB inspection failed" : e.getMessage());
                        });
                    }
                });
            });
        } catch (RuntimeException e) {
            busy = false;
            callback.onError(e.getMessage() == null ? "Permission request failed" : e.getMessage());
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        permissions.close();
        worker.shutdownNow();
    }
}
