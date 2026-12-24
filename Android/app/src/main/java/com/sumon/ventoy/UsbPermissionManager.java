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

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (!action.equals(intent.getAction()) || pending == null) return;
            UsbDevice device = pending;
            finish(manager.hasPermission(device));
        }
    };

    public UsbPermissionManager(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(UsbManager.class);
        if (manager == null) throw new IllegalStateException("USB host unavailable");
        action = this.context.getPackageName() + ".USB_PERMISSION." + java.util.UUID.randomUUID();
        IntentFilter filter = new IntentFilter(action);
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
        if (manager.hasPermission(device)) {
            callback.onResult(device, true);
            return;
        }
        pending = device;
        this.callback = callback;
        Intent intent = new Intent(action).setPackage(context.getPackageName());
        PendingIntent result = PendingIntent.getBroadcast(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        try {
            manager.requestPermission(device, result);
        } catch (RuntimeException e) {
            result.cancel();
            pending = null;
            this.callback = null;
            throw e;
        }
    }

    private void finish(boolean granted) {
        UsbDevice device = pending;
        Callback result = callback;
        pending = null;
        callback = null;
        if (result != null) result.onResult(device, granted);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        context.unregisterReceiver(receiver);
        pending = null;
        callback = null;
    }
}
