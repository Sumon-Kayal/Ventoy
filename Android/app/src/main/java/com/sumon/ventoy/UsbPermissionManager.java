package com.sumon.ventoy;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;

public final class UsbPermissionManager implements AutoCloseable {
    public interface Callback {
        void onResult(UsbDevice device, boolean granted);
    }

    private final Context context;
    private final UsbManager manager;
    private final String action;
    private UsbDevice pending;
    private Callback callback;
    private boolean closed;
    private PendingIntent pendingIntent;
    private String pendingToken;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable timeout = () -> { if (pending != null) finish(false); };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (closed || pending == null) return;
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                if (!isAttached(pending)) finish(false);
                return;
            }
            if (!action.equals(intent.getAction())
                    || !java.util.Objects.equals(pendingToken, intent.getStringExtra("request_token"))) return;
            finish(isAttached(pending) && manager.hasPermission(pending));
        }
    };

    public UsbPermissionManager(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(UsbManager.class);
        if (manager == null) throw new IllegalStateException("USB host unavailable");
        action = this.context.getPackageName() + ".USB_PERMISSION." + java.util.UUID.randomUUID();
        IntentFilter filter = new IntentFilter(action);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            this.context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            this.context.registerReceiver(receiver, filter);
        }
    }

    // Call on the main thread; only one permission request may be active.
    public void request(UsbDevice device, Callback callback) {
        if (closed || pending != null) throw new IllegalStateException("Permission manager unavailable");
        java.util.Objects.requireNonNull(device);
        java.util.Objects.requireNonNull(callback);
        if (!isAttached(device)) {
            callback.onResult(device, false);
            return;
        }
        if (manager.hasPermission(device)) {
            callback.onResult(device, true);
            return;
        }
        pending = device;
        this.callback = callback;
        pendingToken = java.util.UUID.randomUUID().toString();
        Intent intent = new Intent(action).setPackage(context.getPackageName())
                .putExtra("request_token", pendingToken);
        try {
            pendingIntent = PendingIntent.getBroadcast(context, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
            handler.postDelayed(timeout, 120000L);
            manager.requestPermission(device, pendingIntent);
        } catch (RuntimeException e) {
            clearRequest();
            throw e;
        }
    }

    private boolean isAttached(UsbDevice device) {
        return device.equals(manager.getDeviceList().get(device.getDeviceName()));
    }

    private void clearRequest() {
        handler.removeCallbacks(timeout);
        if (pendingIntent != null) pendingIntent.cancel();
        pendingIntent = null;
        pendingToken = null;
        pending = null;
        callback = null;
    }

    private void finish(boolean granted) {
        UsbDevice device = pending;
        Callback result = callback;
        clearRequest();
        if (result != null) result.onResult(device, granted);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        clearRequest();
        context.unregisterReceiver(receiver);
    }
}
