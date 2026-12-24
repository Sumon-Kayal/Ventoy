package com.sumon.ventoy;

import android.app.Activity;
import android.os.Bundle;
import android.hardware.usb.UsbDevice;
import android.widget.*;
import java.util.List;

public class MainActivity extends Activity {
    private VentoyDeviceController controller;
    private LinearLayout deviceList;
    private TextView status;
    private Button refresh;
    private boolean inspecting;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        controller = new VentoyDeviceController(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int)(16 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("Ventoy for Android");
        title.setTextSize(24);
        layout.addView(title);
        refresh = new Button(this);
        refresh.setText("Refresh USB devices");
        refresh.setOnClickListener(v -> refreshDevices());
        layout.addView(refresh);
        status = new TextView(this);
        status.setText("Read-only inspection. No disk changes.");
        layout.addView(status);
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        layout.addView(deviceList);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!inspecting) refreshDevices();
    }

    private void refreshDevices() {
        deviceList.removeAllViews();
        List<UsbDevice> devices = controller.listDevices();
        if (devices.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No compatible USB storage devices detected.");
            deviceList.addView(empty);
        }
        for (UsbDevice device : devices) {
            Button button = new Button(this);
            button.setText(String.format(java.util.Locale.ROOT, "%s (%04x:%04x)",
                    device.getDeviceName(), device.getVendorId(), device.getProductId()));
            button.setEnabled(!inspecting);
            button.setOnClickListener(v -> inspect(device));
            deviceList.addView(button);
        }
    }

    private void inspect(UsbDevice device) {
        if (inspecting) return;
        inspecting = true;
        refresh.setEnabled(false);
        for (int i = 0; i < deviceList.getChildCount(); i++)
            deviceList.getChildAt(i).setEnabled(false);
        status.setText("Requesting USB access and inspecting device...");
        controller.inspect(device, new VentoyDeviceController.Callback() {
            @Override public void onSuccess(VentoyDeviceInspector.Result result) {
                status.setText("Capacity: " + result.capacityBytes + " bytes\nPartition style: "
                        + result.partitionStyle + "\nVentoy: " + result.status);
                finishInspection();
            }
            @Override public void onError(String message) {
                status.setText("Inspection failed: " + message);
                finishInspection();
            }
        });
    }

    private void finishInspection() {
        inspecting = false;
        refresh.setEnabled(true);
        refreshDevices();
    }

    @Override
    protected void onDestroy() {
        if (controller != null) controller.close();
        super.onDestroy();
    }
}
