package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.hardware.usb.UsbDevice;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import android.text.format.Formatter;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private VentoyDeviceController controller;
    private LinearLayout deviceList;
    private TextView status, selection, capacity, partition, ventoy;
    private Button refresh, inspectButton;
    private ProgressBar progress;
    private UsbDevice selected;
    private boolean inspecting, destroyed;

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private TextView text(LinearLayout parent, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setPadding(0, dp(6), 0, dp(6));
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String label) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        parent.addView(view);
        return view;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        controller = new VentoyDeviceController(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        layout.setPadding(pad, pad, pad, pad);
        scroll.addView(layout);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            layout.setPadding(pad + insets.getSystemWindowInsetLeft(),
                    pad + insets.getSystemWindowInsetTop(),
                    pad + insets.getSystemWindowInsetRight(),
                    pad + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        text(layout, "Ventoy for Android", 26);
        text(layout, "Development preview • Read-only", 14);
        text(layout, "USB storage", 20);
        refresh = button(layout, "Refresh USB devices");
        refresh.setOnClickListener(v -> refreshDevices());
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        layout.addView(deviceList);
        selection = text(layout, "Selected device: None", 16);
        inspectButton = button(layout, "Inspect selected device");
        inspectButton.setEnabled(false);
        inspectButton.setOnClickListener(v -> { if (selected != null) inspect(selected); });
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        layout.addView(progress);
        text(layout, "Device information", 20);
        capacity = text(layout, "Capacity: —", 16);
        partition = text(layout, "Partition style: —", 16);
        ventoy = text(layout, "Ventoy: —", 16);
        text(layout, "Operations", 20);
        Button install = button(layout, "Install Ventoy (not available)");
        install.setEnabled(false);
        Button update = button(layout, "Update Ventoy (not available)");
        update.setEnabled(false);
        text(layout, "Installation and update are disabled until the disk-writing engine is implemented and tested.", 14);
        status = text(layout, "Connect a USB storage device using OTG.", 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        button(layout, "About").setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Ventoy for Android")
                .setMessage("0.1.0-dev\nDevelopment preview. USB inspection only. No disk changes are supported.")
                .setPositiveButton("OK", null).show());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!inspecting) refreshDevices();
    }

    private void clearDetails() {
        capacity.setText("Capacity: —");
        partition.setText("Partition style: —");
        ventoy.setText("Ventoy: —");
    }

    private String label(UsbDevice device) {
        return String.format(Locale.ROOT, "%s (%04x:%04x)",
                device.getDeviceName(), device.getVendorId(), device.getProductId());
    }

    private void refreshDevices() {
        if (inspecting || destroyed) return;
        List<UsbDevice> devices = controller.listDevices();
        UsbDevice previous = selected;
        selected = null;
        deviceList.removeAllViews();
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        deviceList.addView(group);
        for (UsbDevice device : devices) {
            RadioButton radio = new RadioButton(this);
            radio.setId(View.generateViewId());
            radio.setText(label(device));
            group.addView(radio);
            radio.setOnClickListener(v -> {
                if (!device.equals(selected)) clearDetails();
                selected = device;
                selection.setText("Selected device: " + label(device));
                inspectButton.setEnabled(true);
                status.setText("Ready to inspect.");
            });
            if (device.equals(previous)) {
                selected = device;
                group.check(radio.getId());
            }
        }
        if (devices.isEmpty()) text(deviceList, "No compatible USB storage detected.", 16);
        if (selected == null) {
            clearDetails();
            selection.setText("Selected device: None");
            status.setText(devices.isEmpty() ? "Connect a compatible USB OTG drive." : "Select a USB device.");
        }
        inspectButton.setEnabled(selected != null);
    }

    private void inspect(UsbDevice device) {
        if (inspecting || destroyed) return;
        inspecting = true;
        refresh.setEnabled(false);
        inspectButton.setEnabled(false);
        RadioGroup group = (RadioGroup) deviceList.getChildAt(0);
        for (int i = 0; i < group.getChildCount(); i++) group.getChildAt(i).setEnabled(false);
        clearDetails();
        progress.setVisibility(View.VISIBLE);
        status.setText("Requesting USB access and inspecting device…");
        controller.inspect(device, new VentoyDeviceController.Callback() {
            @Override public void onSuccess(VentoyDeviceInspector.Result result) {
                if (destroyed) return;
                capacity.setText("Capacity: " + Formatter.formatFileSize(MainActivity.this, result.capacityBytes));
                partition.setText("Partition style: " + result.partitionStyle);
                ventoy.setText("Ventoy: " + result.status);
                status.setText("Inspection complete. No disk changes made.");
                finishInspection();
            }
            @Override public void onError(String message) {
                if (destroyed) return;
                status.setText("Inspection failed: " + message);
                finishInspection();
            }
        });
    }

    private void finishInspection() {
        inspecting = false;
        progress.setVisibility(View.GONE);
        refresh.setEnabled(true);
        refreshDevices();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (controller != null) controller.close();
        super.onDestroy();
    }
}
