package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Standalone UI preview; does not start or simulate disk operations. */
public final class OperationProgressDialog {
    private OperationProgressDialog() {}

    public static void show(Activity activity, boolean update) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);

        TextView status = new TextView(activity);
        status.setText(R.string.operation_waiting);
        content.addView(status);

        ProgressBar progress = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(false);
        progress.setMax(100);
        progress.setProgress(0);
        content.addView(progress, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView percentage = new TextView(activity);
        percentage.setText(activity.getString(R.string.operation_percent, 0));
        content.addView(percentage);

        TextView notice = new TextView(activity);
        notice.setText(R.string.operation_preview);
        content.addView(notice);

        new AlertDialog.Builder(activity)
                .setTitle(update ? R.string.update_progress_title : R.string.install_progress_title)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }
}
