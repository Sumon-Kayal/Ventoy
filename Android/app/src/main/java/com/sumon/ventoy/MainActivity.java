package com.sumon.ventoy;

import android.app.Activity;
import android.os.Bundle;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbConstants;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Button;
import android.widget.ScrollView;

public class MainActivity extends Activity {
    private TextView devices;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("Ventoy for Android");
        title.setTextSize(24);
        layout.addView(title);
        Button refresh = new Button(this);
        refresh.setText("Refresh USB devices");
        refresh.setOnClickListener(v -> refreshDevices());
        layout.addView(refresh);
        devices = new TextView(this);
        layout.addView(devices);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDevices();
    }

    private void refreshDevices() {
        UsbManager manager = getSystemService(UsbManager.class);
        StringBuilder result = new StringBuilder();
        if (manager != null) {
            for (UsbDevice device : manager.getDeviceList().values()) {
                boolean storage = device.getDeviceClass() == UsbConstants.USB_CLASS_MASS_STORAGE;
                for (int i = 0; i < device.getInterfaceCount(); i++) {
                    storage |= device.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE;
                }
                if (storage) {
                    result.append(device.getDeviceName()).append(" — ")
                          .append(String.format(java.util.Locale.ROOT, "%04x:%04x", device.getVendorId(), device.getProductId()))
                          .append('\n');
                }
            }
        }
        devices.setText(result.length() == 0 ? "No USB mass-storage devices detected." : result.toString());
    }
}
