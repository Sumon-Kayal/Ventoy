package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.usb.UsbDevice;
import android.text.format.Formatter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Preview of the confirmation screen. No destructive action is exposed. */
public final class InstallConfirmationDialog {
    private InstallConfirmationDialog() {}

    interface Callback {
        void onConfirmed(UsbDevice device, long capacityBytes,
                         VentoyDiskLayout.Scheme scheme, long reserveMiB);
    }

    public static void show(Activity activity, UsbDevice device, long capacityBytes) {
        show(activity, device, capacityBytes, capacityBytes / 512 > 0x100000000L
                ? VentoyDiskLayout.Scheme.GPT : VentoyDiskLayout.Scheme.MBR, 0, null);
    }

    static void show(Activity activity, UsbDevice device, long capacityBytes,
                     VentoyDiskLayout.Scheme scheme, long reserveMiB, Callback callback) {
        if (device == null || capacityBytes <= 0 || activity.isFinishing()
                || activity.isDestroyed()) return;
        try {
            VentoyDiskLayout.plan(scheme, capacityBytes / 512, 512, reserveMiB);
        } catch (IllegalArgumentException e) {
            new AlertDialog.Builder(activity).setTitle(R.string.confirm_install_title)
                    .setMessage("Invalid installation layout. Reinspect the device and review options.")
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView warning = new TextView(activity);
        warning.setText(R.string.confirm_install_warning);
        content.addView(warning);
        TextView status = new TextView(activity);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        TextView details = new TextView(activity);
        details.setText(activity.getString(R.string.confirm_device_details,
                device.getDeviceName(), device.getVendorId(), device.getProductId(),
                Formatter.formatFileSize(activity, capacityBytes)));
        content.addView(details);
        TextView options = new TextView(activity);
        options.setText("Partition style: " + scheme + "\nReserved space: " + reserveMiB + " MiB");
        content.addView(options);
        CheckBox acknowledge = new CheckBox(activity);
        acknowledge.setText(R.string.confirm_acknowledgement);
        content.addView(acknowledge);
        TextView preview = new TextView(activity);
        preview.setText(R.string.confirm_preview);
        content.addView(preview);
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.confirm_install_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(callback == null ? activity.getString(R.string.install_action_unavailable) : "Confirm preview", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        acknowledge.setEnabled(callback != null);
        acknowledge.setOnCheckedChangeListener((button, checked) ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(checked && callback != null));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (callback == null || !acknowledge.isChecked() || activity.isFinishing()
                    || activity.isDestroyed()) return;
            android.hardware.usb.UsbManager manager =
                    activity.getSystemService(android.hardware.usb.UsbManager.class);
            if (manager == null || !device.equals(manager.getDeviceList().get(device.getDeviceName()))
                    || !manager.hasPermission(device)) {
                acknowledge.setChecked(false);
                status.setText("USB device disconnected or permission lost. Reinspect before continuing.");
                return;
            }
            dialog.dismiss();
            callback.onConfirmed(device, capacityBytes, scheme, reserveMiB);
        });
    }
}
