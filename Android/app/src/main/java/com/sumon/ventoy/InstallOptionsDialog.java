package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.CheckBox;
import android.widget.TextView;
import android.view.View;
import android.widget.ScrollView;

/** Configuration preview only; deliberately exposes no disk-writing callback. */
public final class InstallOptionsDialog {
    private InstallOptionsDialog() {}

    interface Callback { void onSelected(VentoyDiskLayout.Scheme scheme, long reserveMiB); }

    public static void show(Activity activity) {
        show(activity, 0, null);
    }

    static void show(Activity activity, long capacityBytes, Callback callback) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        TextView warning = new TextView(activity);
        warning.setText(R.string.install_preview_warning);
        content.addView(warning);
        TextView heading = new TextView(activity);
        heading.setText(R.string.partition_style);
        heading.setAccessibilityHeading(true);
        content.addView(heading);
        RadioGroup styles = new RadioGroup(activity);
        styles.setOrientation(RadioGroup.VERTICAL);
        RadioButton mbr = new RadioButton(activity);
        mbr.setId(View.generateViewId());
        mbr.setText(R.string.partition_mbr);
        styles.addView(mbr);
        RadioButton gpt = new RadioButton(activity);
        gpt.setId(View.generateViewId());
        gpt.setText(R.string.partition_gpt);
        styles.addView(gpt);
        boolean requiresGpt = capacityBytes / 512 > 0x100000000L;
        mbr.setEnabled(!requiresGpt);
        styles.check(requiresGpt ? gpt.getId() : mbr.getId());
        content.addView(styles);
        CheckBox secureBoot = new CheckBox(activity);
        secureBoot.setText(R.string.secure_boot_support);
        secureBoot.setChecked(false);
        content.addView(secureBoot);
        secureBoot.setEnabled(false);
        TextView reserveLabel = new TextView(activity);
        reserveLabel.setText(R.string.reserved_space_label);
        content.addView(reserveLabel);
        android.widget.EditText reserve = new android.widget.EditText(activity);
        reserve.setId(View.generateViewId());
        reserveLabel.setLabelFor(reserve.getId());
        reserve.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        reserve.setText("0");
        reserve.setSingleLine(true);
        reserve.setSelectAllOnFocus(true);
        content.addView(reserve);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.install_options_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(callback == null ? activity.getString(R.string.install_action_unavailable) : activity.getString(R.string.review_installation), null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(callback != null && capacityBytes > 0);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (callback == null || capacityBytes <= 0) return;
            try {
                long reserved = Long.parseLong(reserve.getText().toString().trim());
                VentoyDiskLayout.Scheme scheme = styles.getCheckedRadioButtonId() == gpt.getId()
                        ? VentoyDiskLayout.Scheme.GPT : VentoyDiskLayout.Scheme.MBR;
                VentoyDiskLayout.plan(scheme, capacityBytes / 512, 512, reserved);
                dialog.dismiss();
                callback.onSelected(scheme, reserved);
            } catch (IllegalArgumentException e) {
                reserve.setError(activity.getString(R.string.invalid_reservation));
            }
        });
    }
}
