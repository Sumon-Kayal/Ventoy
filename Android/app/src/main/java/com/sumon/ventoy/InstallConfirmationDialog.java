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

    public static void show(Activity activity, UsbDevice device, long capacityBytes) {
        if (device == null || capacityBytes <= 0 || activity.isFinishing()) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView warning = new TextView(activity);
        warning.setText(R.string.confirm_install_warning);
        content.addView(warning);
        TextView details = new TextView(activity);
        details.setText(activity.getString(R.string.confirm_device_details,
                device.getDeviceName(), device.getVendorId(), device.getProductId(),
                Formatter.formatFileSize(activity, capacityBytes)));
        content.addView(details);
        CheckBox acknowledge = new CheckBox(activity);
        acknowledge.setText(R.string.confirm_acknowledgement);
        content.addView(acknowledge);
        TextView preview = new TextView(activity);
        preview.setText(R.string.confirm_preview);
        content.addView(preview);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.confirm_install_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.install_action_unavailable, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }
}
