package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.usb.UsbDevice;
import android.text.format.Formatter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** Preview of the confirmation screen. No destructive action is exposed. */
public final class InstallConfirmationDialog {
    private InstallConfirmationDialog() {}

    public static void show(Activity activity, UsbDevice device, long capacityBytes) {
        if (device == null || capacityBytes <= 0 || activity.isFinishing()) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView warning = new TextView(activity);
        warning.setText("Installing Ventoy will erase all data on this USB drive. Back up important files before continuing.");
        content.addView(warning);
        TextView details = new TextView(activity);
        details.setText(String.format(Locale.ROOT, "%s (%04x:%04x)\nCapacity: %s",
                device.getDeviceName(), device.getVendorId(), device.getProductId(),
                Formatter.formatFileSize(activity, capacityBytes)));
        content.addView(details);
        CheckBox acknowledge = new CheckBox(activity);
        acknowledge.setText("I understand that all data on this drive will be erased.");
        content.addView(acknowledge);
        TextView preview = new TextView(activity);
        preview.setText("Preview only. Installation is disabled.");
        content.addView(preview);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Confirm installation")
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Install unavailable", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }
}
