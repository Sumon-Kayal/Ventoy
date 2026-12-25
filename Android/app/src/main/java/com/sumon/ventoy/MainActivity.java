package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.view.View;
import android.widget.*;
import android.text.format.Formatter;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private VentoyDeviceController controller;
    private UsbConnectionMonitor monitor;
    private long inspectedCapacity;
    private boolean topologyChanged;
    private LinearLayout deviceList;
    private TextView status, selection, capacity, partition, ventoy, nativeDetails;
    private Button refresh, inspectButton, installOptions, confirmationPreview;
    private ProgressBar progress;
    private UsbDevice selected;
    private boolean inspecting, destroyed;
    private OperationProgressDialog.Live liveInstallation;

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

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(SettingsDialog.themedContext(base));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        controller = new VentoyDeviceController(this);
        if (getPreferences(MODE_PRIVATE).getBoolean("installation_pending", false)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.install_progress_title)
                    .setMessage(R.string.previous_install_incomplete)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
        monitor = new UsbConnectionMonitor(this, () -> {
            topologyChanged = true;
            if (!inspecting) refreshDevices();
        });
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
        text(layout, getString(R.string.screen_title), 26).setAccessibilityHeading(true);
        text(layout, getString(R.string.preview_label), 14);
        text(layout, getString(R.string.usb_storage), 20).setAccessibilityHeading(true);
        refresh = button(layout, getString(R.string.refresh_devices));
        refresh.setOnClickListener(v -> refreshDevices());
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        layout.addView(deviceList);
        selection = text(layout, getString(R.string.selected_none), 16);
        inspectButton = button(layout, getString(R.string.inspect_device));
        inspectButton.setEnabled(false);
        inspectButton.setOnClickListener(v -> { if (selected != null) inspect(selected); });
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        layout.addView(progress);
        text(layout, getString(R.string.device_information), 20).setAccessibilityHeading(true);
        capacity = text(layout, getString(R.string.capacity_unknown), 16);
        partition = text(layout, getString(R.string.partition_unknown), 16);
        ventoy = text(layout, getString(R.string.ventoy_unknown), 16);
        nativeDetails = text(layout, "", 16);
        nativeDetails.setVisibility(View.GONE);
        text(layout, getString(R.string.operations), 20).setAccessibilityHeading(true);
        Button install = button(layout, getString(R.string.install_unavailable));
        install.setEnabled(false);
        Button update = button(layout, getString(R.string.update_unavailable));
        update.setEnabled(false);
        text(layout, getString(R.string.operations_disabled), 14);
        installOptions = button(layout, getString(R.string.install_options_title));
        installOptions.setEnabled(false);
        installOptions.setOnClickListener(v -> {
            if (inspecting || selected == null || inspectedCapacity <= 0 || topologyChanged) {
                status.setText(getString(R.string.ready_to_inspect));
                return;
            }
            final UsbDevice target = selected;
            final long bytes = inspectedCapacity;
            InstallOptionsDialog.show(this, bytes, (scheme, reserve) -> {
                if (destroyed || inspecting || topologyChanged || !target.equals(selected)
                        || bytes != inspectedCapacity) return;
                InstallConfirmationDialog.show(this, target, bytes, scheme, reserve,
                        (device, confirmedBytes, confirmedScheme, confirmedReserve) -> {
                            if (destroyed || inspecting || topologyChanged || !device.equals(selected)
                                    || confirmedBytes != inspectedCapacity) return;
                            new AlertDialog.Builder(this)
                                    .setTitle(R.string.install_options_title)
                                    .setMessage(R.string.configuration_reviewed)
                                    .setPositiveButton(android.R.string.ok, null).show();
                        });
            });
        });
        confirmationPreview = button(layout, getString(R.string.confirm_install_title));
        confirmationPreview.setEnabled(false);
        confirmationPreview.setOnClickListener(v -> {
            if (!inspecting && !topologyChanged && selected != null && inspectedCapacity > 0)
                InstallConfirmationDialog.show(this, selected, inspectedCapacity);
            else status.setText(getString(R.string.ready_to_inspect));
        });
        button(layout, getString(R.string.install_progress_title)).setOnClickListener(v -> OperationProgressDialog.show(this, false));
        button(layout, getString(R.string.update_progress_title)).setOnClickListener(v -> OperationProgressDialog.show(this, true));
        button(layout, getString(R.string.settings)).setOnClickListener(v -> {
            if (!inspecting) SettingsDialog.show(this);
        });
        status = text(layout, getString(R.string.connect_usb), 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        button(layout, getString(R.string.about)).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(getString(R.string.screen_title))
                .setMessage(getString(R.string.about_message, "0.1.0-dev"))
                .setPositiveButton(android.R.string.ok, null).show());
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        monitor.start();
    }

    @Override protected void onStop() {
        monitor.close();
        topologyChanged = true;
        updatePreviewControls();
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!inspecting) refreshDevices();
    }

    private void clearDetails() {
        inspectedCapacity = 0;
        updatePreviewControls();
        capacity.setText(getString(R.string.capacity_unknown));
        partition.setText(getString(R.string.partition_unknown));
        ventoy.setText(getString(R.string.ventoy_unknown));
        nativeDetails.setText("");
        nativeDetails.setVisibility(View.GONE);
    }

    private void updatePreviewControls() {
        boolean ready = !destroyed && !inspecting && !topologyChanged
                && selected != null && inspectedCapacity > 0;
        installOptions.setEnabled(ready);
        confirmationPreview.setEnabled(ready);
    }

    private String label(UsbDevice device) {
        return String.format(Locale.ROOT, "%s (%04x:%04x)",
                device.getDeviceName(), device.getVendorId(), device.getProductId());
    }

    private void refreshDevices() {
        if (inspecting || destroyed) return;
        List<UsbDevice> devices = controller.listDevices();
        UsbDevice previous = topologyChanged ? null : selected;
        topologyChanged = false;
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
                selection.setText(getString(R.string.selected_device, label(device)));
                inspectButton.setEnabled(true);
                status.setText(getString(R.string.ready_to_inspect));
            });
            if (device.equals(previous)) {
                selected = device;
                group.check(radio.getId());
            }
        }
        if (devices.isEmpty()) text(deviceList, getString(R.string.no_compatible_usb), 16);
        if (selected == null) {
            clearDetails();
            selection.setText(getString(R.string.selected_none));
            status.setText(devices.isEmpty() ? getString(R.string.connect_compatible_usb) : getString(R.string.select_device));
        }
        inspectButton.setEnabled(selected != null);
        updatePreviewControls();
    }

    private void inspect(UsbDevice device) {
        if (inspecting || destroyed) return;
        inspecting = true;
        updatePreviewControls();
        refresh.setEnabled(false);
        inspectButton.setEnabled(false);
        RadioGroup group = (RadioGroup) deviceList.getChildAt(0);
        for (int i = 0; i < group.getChildCount(); i++) group.getChildAt(i).setEnabled(false);
        clearDetails();
        progress.setVisibility(View.VISIBLE);
        status.setText(getString(R.string.inspecting_device));
        controller.inspect(device, new VentoyDeviceController.Callback() {
            @Override public void onSuccess(VentoyDeviceInspector.Result result) {
                onInspection(result, null, null);
            }
            @Override public void onInspection(VentoyDeviceInspector.Result result,
                                               NativeVentoyBridge.InstallationInfo metadata,
                                               String warning) {
                if (destroyed) return;
                if (topologyChanged || !device.equals(selected)) {
                    clearDetails();
                    finishInspection();
                    return;
                }
                inspectedCapacity = result.capacityBytes;
                capacity.setText(getString(R.string.capacity_value, Formatter.formatFileSize(MainActivity.this, result.capacityBytes)));
                partition.setText(getString(R.string.partition_value, result.partitionStyle));
                ventoy.setText(getString(R.string.ventoy_value, result.status));
                if (metadata != null) {
                    partition.setText(getString(R.string.partition_value,
                            getString(metadata.partitionStyle == NativeVentoyBridge.PartitionStyle.MBR
                                    ? R.string.partition_mbr : R.string.partition_gpt)));
                    int secureBoot;
                    switch (metadata.secureBoot) {
                        case ENABLED: secureBoot = R.string.native_secure_boot_enabled; break;
                        case DISABLED: secureBoot = R.string.native_secure_boot_disabled; break;
                        default: secureBoot = R.string.native_secure_boot_unknown; break;
                    }
                    nativeDetails.setText(getString(R.string.native_inspection_details,
                            getString(R.string.native_ventoy_version, metadata.version),
                            getString(R.string.native_secure_boot_configuration, getString(secureBoot)),
                            getString(R.string.native_reserved_space, Formatter.formatFileSize(
                                    MainActivity.this, metadata.reservedTailSectors * 512L)),
                            getString(R.string.native_inspection_disclaimer)));
                    nativeDetails.setVisibility(View.VISIBLE);
                } else if (warning != null) {
                    nativeDetails.setText(getString(R.string.native_inspection_warning_details,
                            getString(R.string.native_inspection_warning, warning),
                            getString(R.string.native_inspection_heuristic)));
                    nativeDetails.setVisibility(View.VISIBLE);
                }
                status.setText(getString(R.string.inspection_complete));
                finishInspection();
            }
            @Override public void onError(String message) {
                if (destroyed) return;
                status.setText(getString(R.string.inspection_failed, message));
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

    // Internal integration only; public destructive entry remains gated pending validation.
    private void startInstallation(UsbDevice device, long bytes,
                                   VentoyDiskLayout.Scheme scheme, long reserve) {
        if (destroyed || inspecting || topologyChanged || !device.equals(selected)
                || bytes != inspectedCapacity) return;
        final VentoyAssets assets = new VentoyAssets(getAssets());
        final VentoyAssetManifest manifest;
        final byte[] upcase;
        try {
            manifest = VentoyAssetManifest.load(getAssets());
            upcase = assets.upcase(manifest.upcaseHash());
        } catch (Exception e) {
            status.setText(getString(R.string.install_assets_unavailable, e.getMessage()));
            return;
        }
        inspecting = true;
        updatePreviewControls();
        refresh.setEnabled(false);
        inspectButton.setEnabled(false);
        RadioGroup group = (RadioGroup) deviceList.getChildAt(0);
        for (int i = 0; i < group.getChildCount(); i++) group.getChildAt(i).setEnabled(false);
        if (!getPreferences(MODE_PRIVATE).edit().putBoolean("installation_pending", true).commit()) {
            finishInspection();
            status.setText(R.string.install_safety_state_error);
            return;
        }
        liveInstallation = new OperationProgressDialog.Live(this, controller::cancelInstallation);
        controller.install(device, bytes, scheme, reserve, assets, manifest.bootHash(),
                manifest.coreHash(), manifest.efiHash(), upcase, false, true,
                new VentoyDeviceController.InstallCallback() {
                    @Override public void onProgress(String stage) {
                        if (!destroyed && liveInstallation != null) liveInstallation.stage(stage);
                    }
                    @Override public void onSuccess() {
                        complete(true, getString(R.string.install_writes_verified));
                    }
                    @Override public void onError(String message) {
                        complete(false, message);
                    }
                    private void complete(boolean success, String message) {
                        if (destroyed) return;
                        if (success) getPreferences(MODE_PRIVATE).edit().remove("installation_pending").apply();
                        if (liveInstallation != null) liveInstallation.finish(success, message);
                        clearDetails();
                        finishInspection();
                        status.setText(message);
                    }
                });
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (liveInstallation != null) liveInstallation.dismiss();
        if (monitor != null) monitor.close();
        if (controller != null) controller.close();
        super.onDestroy();
    }
}
