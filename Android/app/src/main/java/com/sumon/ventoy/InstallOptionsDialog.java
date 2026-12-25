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
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;

/** Configuration preview only; deliberately exposes no disk-writing callback. */
public final class InstallOptionsDialog {
    private InstallOptionsDialog() {}

    interface Callback { void onSelected(VentoyDiskLayout.Scheme scheme, long reserveMiB); }
    interface PreviewCallback {
        void onSelected(VentoyDiskLayout.Scheme scheme, long reserveMiB, boolean secureBoot);
    }

    public static void show(Activity activity) {
        show(activity, 0, null);
    }

    static void show(Activity activity, long capacityBytes, Callback callback) {
        showPreview(activity, capacityBytes, callback == null ? null :
                (scheme, reserve, secure) -> callback.onSelected(scheme, reserve));
    }

    static AlertDialog showPreview(Activity activity, long capacityBytes, PreviewCallback callback) {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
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
        secureBoot.setChecked(true);
        content.addView(secureBoot);
        secureBoot.setEnabled(callback != null);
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
        TextView summary = new TextView(activity);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(summary);
        Runnable updateSummary = () -> {
            reserve.setError(null);
            try {
                if (capacityBytes <= 0 || capacityBytes % 512 != 0)
                    throw new IllegalArgumentException("Invalid capacity");
                long reserved = Long.parseLong(reserve.getText().toString().trim());
                VentoyDiskLayout.Scheme scheme = styles.getCheckedRadioButtonId() == gpt.getId()
                        ? VentoyDiskLayout.Scheme.GPT : VentoyDiskLayout.Scheme.MBR;
                VentoyDiskLayout plan = VentoyDiskLayout.plan(scheme, capacityBytes / 512, 512, reserved);
                summary.setText(activity.getString(R.string.layout_estimate,
                        Formatter.formatFileSize(activity, plan.dataSectors * 512L),
                        Formatter.formatFileSize(activity, plan.efiSectors * 512L)));
            } catch (IllegalArgumentException e) {
                summary.setText(R.string.layout_invalid);
            }
        };
        styles.setOnCheckedChangeListener((group, id) -> updateSummary.run());
        reserve.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateSummary.run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        updateSummary.run();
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
            if (callback == null || capacityBytes <= 0 || activity.isDestroyed() || activity.isFinishing()) return;
            final long reserved;
            final VentoyDiskLayout.Scheme scheme = styles.getCheckedRadioButtonId() == gpt.getId()
                    ? VentoyDiskLayout.Scheme.GPT : VentoyDiskLayout.Scheme.MBR;
            try {
                if (capacityBytes % 512 != 0) throw new IllegalArgumentException("Invalid capacity");
                reserved = Long.parseLong(reserve.getText().toString().trim());
                VentoyDiskLayout.plan(scheme, capacityBytes / 512, 512, reserved);
            } catch (IllegalArgumentException e) {
                reserve.setError(activity.getString(R.string.invalid_reservation));
                return;
            }
            dialog.dismiss();
            callback.onSelected(scheme, reserved, secureBoot.isChecked());
        });
        return dialog;
    }
}
