package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Standalone UI preview; does not start or simulate disk operations. */
public final class OperationProgressDialog {
    private OperationProgressDialog() {}

    /** Live stage reporting; no fabricated byte-level percentage. */
    static final class Live {
        private final Activity activity;
        private final AlertDialog dialog;
        private final TextView status;
        private final ProgressBar progress;
        private boolean finished, cancelling;
        private final TextView notice;

        Live(Activity activity) {
            this(activity, null);
        }

        Live(Activity activity, Runnable cancelAction) {
            this.activity = activity;
            LinearLayout content = new LinearLayout(activity);
            content.setOrientation(LinearLayout.VERTICAL);
            int pad = Math.round(24 * activity.getResources().getDisplayMetrics().density);
            content.setPadding(pad, pad, pad, pad);
            status = new TextView(activity);
            status.setText(R.string.operation_waiting);
            status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
            content.addView(status);
            progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true);
            content.addView(progress);
            notice = new TextView(activity);
            notice.setText("Do not disconnect the USB drive while installation is running.");
            content.addView(notice);
            AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                    .setTitle(R.string.install_progress_title)
                    .setView(content).setCancelable(false)
                    .setPositiveButton(android.R.string.ok, null);
            if (cancelAction != null) builder.setNegativeButton(android.R.string.cancel, null);
            dialog = builder.create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            if (cancelAction != null) {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                    if (finished || cancelling) return;
                    cancelling = true;
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                    status.setText("Cancellation requested. Waiting for the current operation to stop.");
                    notice.setText("Do not disconnect yet. Previously written data cannot be restored automatically.");
                    cancelAction.run();
                });
            }
        }

        void stage(String message) {
            if (!finished && !cancelling && !activity.isDestroyed() && dialog.isShowing())
                status.setText(message);
        }

        void finish(boolean success, String message) {
            if (finished) return;
            finished = true;
            if (activity.isDestroyed() || !dialog.isShowing()) return;
            status.setText(message);
            progress.setIndeterminate(false);
            progress.setMax(100);
            progress.setProgress(success ? 100 : 0);
            if (!success) progress.setVisibility(android.view.View.GONE);
            notice.setVisibility(android.view.View.GONE);
            if (dialog.getButton(AlertDialog.BUTTON_NEGATIVE) != null)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(android.view.View.GONE);
            dialog.setCancelable(true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        }

        void dismiss() {
            finished = true;
            if (dialog.isShowing()) dialog.dismiss();
        }
    }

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
