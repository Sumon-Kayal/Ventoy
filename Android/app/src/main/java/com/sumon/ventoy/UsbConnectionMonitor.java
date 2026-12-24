package com.sumon.ventoy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbManager;
import android.os.Build;

/** Reports USB topology changes; callers must re-enumerate actual devices. */
public final class UsbConnectionMonitor implements AutoCloseable {
    private final Context context;
    private final Runnable onChanged;
    private boolean registered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (registered && (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)
                    || UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action))) {
                onChanged.run();
            }
        }
    };

    public UsbConnectionMonitor(Context context, Runnable onChanged) {
        this.context = context.getApplicationContext();
        this.onChanged = java.util.Objects.requireNonNull(onChanged);
    }

    /** Call from the main thread while the UI is active. */
    public void start() {
        if (registered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        registered = true;
    }

    /** Call from the main thread when the UI is no longer active. */
    @Override
    public void close() {
        if (!registered) return;
        registered = false;
        context.unregisterReceiver(receiver);
    }
}
