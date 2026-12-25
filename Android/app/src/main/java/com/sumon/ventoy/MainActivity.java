package com.sumon.ventoy;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.view.View;
import android.widget.*;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.WindowInsets;
import android.text.format.Formatter;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private VentoyDeviceController controller;
    private UsbConnectionMonitor monitor;
    private long inspectedCapacity;
    private int inspectedBlockSize;
    private boolean topologyChanged;
    private LinearLayout deviceList;
    private TextView status, selection, capacity, blockSize, partition, ventoy, nativeDetails;
    private Button refresh, inspectButton, settingsButton;
    private ProgressBar progress;
    private UsbDevice selected;
    private boolean inspecting, destroyed;
    private OperationProgressDialog.Live liveInstallation;
    private AlertDialog nativeConfirmation, optionsDialog;
    private Button nativeInstallPreview, nativeUpdatePreview;
    private TextView nativeAssetStatus, installHint, updateHint;
    private boolean nativeAssetsReady, nativeOperation;
    private boolean assetCheckComplete;
    private long selectionGeneration;
    private long nativeGeneration;
    private boolean activityStarted;
    private NativeVentoyBridge.InstallationInfo inspectedNative;
    private final android.os.Handler nativeHandler=new android.os.Handler(android.os.Looper.getMainLooper());

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private TextView text(LinearLayout parent, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setPadding(0, dp(4), 0, dp(4));
        parent.addView(view);
        return view;
    }

    private TextView heading(LinearLayout parent, int label, int size) {
        TextView view = text(parent, getString(label), size);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setAccessibilityHeading(true);
        return view;
    }

    private Button button(LinearLayout parent, String label) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        parent.addView(view);
        return view;
    }

    private Button primaryButton(LinearLayout parent, int label) {
        Button view = button(parent, getString(label));
        view.setBackgroundTintList(getColorStateList(R.color.primary_button_background));
        view.setTextColor(getColorStateList(R.color.primary_button_text));
        return view;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable background = new GradientDrawable();
        background.setColor(getColor(R.color.screen_surface));
        background.setCornerRadius(dp(16));
        background.setStroke(dp(1), getColor(R.color.screen_outline));
        section.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        parent.addView(section, params);
        return section;
    }

    private void secondary(TextView view) {
        view.setTextColor(getColor(R.color.screen_secondary_text));
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(SettingsDialog.themedContext(base));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        controller = createDeviceController();
        if (getPreferences(MODE_PRIVATE).getBoolean("installation_pending", false)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.install_progress_title)
                    .setMessage(R.string.previous_install_incomplete)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
        monitor = new UsbConnectionMonitor(this, () -> {
            invalidateSelection();
            if (nativeOperation) {
                controller.cancelInstallation();
                if (nativeConfirmation != null) nativeConfirmation.dismiss();
            }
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
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                layout.setPadding(pad + safe.left, pad + safe.top,
                        pad + safe.right, pad + safe.bottom);
            } else {
                layout.setPadding(pad + insets.getSystemWindowInsetLeft(),
                        pad + insets.getSystemWindowInsetTop(),
                        pad + insets.getSystemWindowInsetRight(),
                        pad + insets.getSystemWindowInsetBottom());
            }
            return insets.consumeSystemWindowInsets();
        });
        heading(layout, R.string.screen_title, 28);
        secondary(text(layout, getString(R.string.preview_label), 14));
        status = text(layout, getString(R.string.connect_usb), 16);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        LinearLayout storage = card(layout);
        heading(storage, R.string.usb_storage, 20);
        refresh = button(storage, getString(R.string.refresh_devices));
        refresh.setOnClickListener(v -> {
            selectionGeneration++;
            clearDetails();
            if (selected != null) status.setText(R.string.ready_to_inspect);
            refreshDevices();
        });
        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        storage.addView(deviceList);
        selection = text(storage, getString(R.string.selected_none), 14);
        secondary(selection);
        inspectButton = primaryButton(storage, R.string.inspect_device);
        inspectButton.setEnabled(false);
        inspectButton.setOnClickListener(v -> { if (selected != null) inspect(selected); });
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        storage.addView(progress);

        LinearLayout information = card(layout);
        heading(information, R.string.device_information, 20);
        capacity = text(information, getString(R.string.capacity_unknown), 16);
        blockSize = text(information, getString(R.string.logical_sector_unknown), 16);
        partition = text(information, getString(R.string.partition_unknown), 16);
        ventoy = text(information, getString(R.string.ventoy_unknown), 16);
        nativeDetails = text(information, "", 16);
        nativeDetails.setVisibility(View.GONE);

        LinearLayout actions = card(layout);
        heading(actions, R.string.operations, 20);
        secondary(text(actions, getString(R.string.operations_disabled), 14));
        nativeAssetStatus = text(actions, getString(R.string.native_assets_checking), 14);
        nativeAssetStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        nativeInstallPreview = primaryButton(actions, R.string.preview_install);
        installHint = text(actions, "", 14);
        secondary(installHint);
        nativeUpdatePreview = button(actions, getString(R.string.preview_update));
        updateHint = text(actions, "", 14);
        secondary(updateHint);
        nativeInstallPreview.setEnabled(false);
        nativeUpdatePreview.setEnabled(false);
        nativeInstallPreview.setOnClickListener(v -> showInstallPreview());
        nativeUpdatePreview.setOnClickListener(v -> {
            if (nativeReady() && inspectedNative != null)
                chooseNativeSecureBoot(selected, inspectedCapacity, null, 0);
        });

        LinearLayout preferences = card(layout);
        settingsButton = button(preferences, getString(R.string.settings));
        settingsButton.setOnClickListener(v -> {
            if (!inspecting) SettingsDialog.show(this);
        });
        button(preferences, getString(R.string.about)).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(getString(R.string.screen_title))
                .setMessage(getString(R.string.about_message, BuildConfig.VERSION_NAME))
                .setPositiveButton(android.R.string.ok, null).show());
        updatePreviewControls();
        setContentView(scroll);
        checkNativeAssets(available -> {
            nativeHandler.post(() -> {
                if(destroyed) return;
                assetCheckComplete = true;
                nativeAssetsReady=available;
                nativeAssetStatus.setText(available?getString(R.string.native_assets_ready):getString(R.string.native_assets_unavailable));
                updatePreviewControls();
            });
        });
    }

    @Override protected void onStart() {
        super.onStart();
        activityStarted=true;
        monitor.start();
    }

    @Override protected void onStop() {
        activityStarted=false;
        monitor.close();
        if(nativeOperation) controller.cancelInstallation();
        if(nativeConfirmation!=null) nativeConfirmation.dismiss();
        if(liveInstallation!=null) liveInstallation.dismiss();
        invalidateSelection();
        updatePreviewControls();
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!inspecting) refreshDevices();
    }

    private void clearDetails() {
        inspectedCapacity = 0;
        inspectedBlockSize = 0;
        inspectedNative=null;
        updatePreviewControls();
        capacity.setText(getString(R.string.capacity_unknown));
        blockSize.setText(R.string.logical_sector_unknown);
        partition.setText(getString(R.string.partition_unknown));
        ventoy.setText(getString(R.string.ventoy_unknown));
        nativeDetails.setText("");
        nativeDetails.setVisibility(View.GONE);
    }

    private void invalidateSelection() {
        topologyChanged = true;
        selectionGeneration++;
        if (optionsDialog != null) {
            optionsDialog.dismiss();
            optionsDialog = null;
        }
    }

    private boolean inspectionReady() {
        return activityStarted && !destroyed && !inspecting && !topologyChanged
                && selected != null && inspectedCapacity > 0;
    }

    private boolean supportedLayoutReady() {
        return inspectionReady() && inspectedBlockSize == VentoyDiskLayout.SECTOR_SIZE
                && inspectedCapacity % inspectedBlockSize == 0;
    }

    private boolean currentSelection(UsbDevice device, long bytes, long generation) {
        return supportedLayoutReady() && generation == selectionGeneration
                && device.equals(selected) && bytes == inspectedCapacity;
    }

    private void updatePreviewControls() {
        boolean inspected = inspectionReady();
        boolean ready = supportedLayoutReady();
        nativeInstallPreview.setEnabled(ready);
        nativeUpdatePreview.setEnabled(ready && nativeAssetsReady && inspectedNative != null);
        settingsButton.setEnabled(!inspecting);
        installHint.setText(!inspected ? R.string.preview_inspect_first :
                !ready ? R.string.preview_requires_512_sectors : nativeAssetsReady ? R.string.preview_install_ready : R.string.preview_layout_only);
        updateHint.setText(!inspected ? R.string.preview_inspect_first :
                !ready ? R.string.preview_requires_512_sectors : inspectedNative == null ? R.string.preview_update_requires_installation :
                !assetCheckComplete ? R.string.native_assets_checking :
                !nativeAssetsReady ? R.string.preview_update_requires_assets : R.string.preview_update_ready);
    }

    private void showInstallPreview() {
        if (!supportedLayoutReady()) return;
        UsbDevice device = selected;
        long bytes = inspectedCapacity;
        long generation = selectionGeneration;
        optionsDialog = InstallOptionsDialog.showPreview(this, bytes, (scheme, reserve, secure) -> {
            if (!currentSelection(device, bytes, generation)) return;
            if (nativeAssetsReady) {
                startNativePreview(device, bytes, scheme, reserve, secure);
            } else {
                // This geometry-only review is never sent to the installation engine.
                showLayoutReview(device, bytes, scheme, reserve, secure);
            }
        });
    }

    private void showLayoutReview(UsbDevice device, long bytes, VentoyDiskLayout.Scheme scheme,
                                  long reserve, boolean secure) {
        VentoyDiskLayout plan = VentoyDiskLayout.plan(scheme, bytes / 512, 512, reserve);
        String details = getString(R.string.layout_review_details, label(device),
                Formatter.formatFileSize(this, bytes), scheme.name(), reserve,
                Formatter.formatFileSize(this, plan.dataSectors * 512L),
                Formatter.formatFileSize(this, plan.efiSectors * 512L),
                getString(secure ? R.string.native_secure_boot_enabled :
                        R.string.native_secure_boot_disabled));
        optionsDialog = new AlertDialog.Builder(this).setTitle(R.string.confirm_install_title)
                .setMessage(details + "\n\n" + getString(R.string.native_plan_install_warning)
                        + "\n\n" + getString(R.string.layout_review_only))
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private String label(UsbDevice device) {
        String identity = String.format(Locale.ROOT, "%04x:%04x", device.getVendorId(), device.getProductId());
        String product = device.getProductName();
        return product == null || product.trim().isEmpty()
                ? getString(R.string.usb_device_identity, device.getDeviceName(), identity)
                : getString(R.string.usb_named_device_identity, product, identity, device.getDeviceName());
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
            radio.setMinHeight(dp(48));
            group.addView(radio);
            radio.setOnClickListener(v -> {
                if (!device.equals(selected)) {
                    selectionGeneration++;
                    clearDetails();
                }
                selected = device;
                selection.setText(getString(R.string.selected_device, label(device)));
                inspectButton.setEnabled(true);
                if (inspectedCapacity <= 0) status.setText(getString(R.string.ready_to_inspect));
                updatePreviewControls();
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
        selectionGeneration++;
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
                inspectedBlockSize = result.logicalBlockSize;
                inspectedNative=metadata;
                blockSize.setText(getString(R.string.logical_sector_value, inspectedBlockSize));
                capacity.setText(getString(R.string.capacity_value, Formatter.formatFileSize(MainActivity.this, result.capacityBytes)));
                partition.setText(getString(R.string.partition_value, getString(
                        result.partitionStyle == PartitionTable.Kind.MBR ? R.string.partition_mbr :
                        result.partitionStyle == PartitionTable.Kind.GPT_CANDIDATE
                                ? R.string.partition_gpt_candidate : R.string.partition_unrecognized)));
                ventoy.setText(getString(R.string.ventoy_value, getString(metadata != null
                        ? R.string.ventoy_identified
                        : result.status == VentoyDeviceInspector.Status.POSSIBLE_VENTOY
                                ? R.string.ventoy_possible : R.string.ventoy_not_recognized)));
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

    // Instance-scoped seams: production still uses the real controller and never authorizes writes.
    VentoyDeviceController createDeviceController(){
        return new VentoyDeviceController(this);
    }

    void checkNativeAssets(java.util.function.Consumer<Boolean> result){
        new Thread(() -> {
            boolean available=false;
            try {available=controller.nativeAssetsAvailable();}
            catch(RuntimeException ignored){ /* Fail closed. */ }
            result.accept(available);
        },"ventoy-asset-check").start();
    }

    static NativeVentoyBridge.InstallationConfiguration nativeConfiguration(
            VentoyDiskLayout.Scheme scheme,long reserve,boolean secure){
        java.util.Objects.requireNonNull(scheme);
        NativeVentoyBridge.PartitionStyle style=NativeVentoyBridge.PartitionStyle.valueOf(scheme.name());
        boolean gpt=style==NativeVentoyBridge.PartitionStyle.GPT;
        return new NativeVentoyBridge.InstallationConfiguration(style,
                Math.multiplyExact(reserve,2048L),!gpt,secure,0,
                new java.security.SecureRandom().nextInt() & 0xffffffffL,"Ventoy",
                gpt?java.util.UUID.randomUUID():null,
                gpt?java.util.UUID.randomUUID():null,
                gpt?java.util.UUID.randomUUID():null);
    }

    String formatNativePlan(UsbDevice device,long bytes,
            NativeVentoyBridge.InstallationConfiguration requested,boolean secure,
            VentoyDeviceController.NativeApproval approval){
        NativeVentoyBridge.InstallationPlan i=approval.installation;
        NativeVentoyBridge.UpdatePlan u=approval.update;
        if((i==null)==(u==null)) throw new IllegalArgumentException("Invalid native plan");
                byte[] uuid=i!=null?i.diskUuid():u.diskUuid();
                StringBuilder identity=new StringBuilder();
                for(byte value:uuid) identity.append(String.format(Locale.ROOT,"%02x",value&255));
                return getString(R.string.native_plan_details,
                        getString(R.string.native_plan_device,label(device)),
                        getString(R.string.capacity_value,Formatter.formatFileSize(MainActivity.this,bytes)),
                        getString(R.string.native_plan_uuid,identity.toString()),
                        getString(R.string.partition_value,getString(
                                (i!=null?requested.style:u.installed.partitionStyle)==NativeVentoyBridge.PartitionStyle.MBR
                                        ?R.string.partition_mbr:R.string.partition_gpt)),
                        getString(R.string.native_plan_data,i!=null?i.dataStart:u.installed.dataStart,
                                i!=null?i.dataSectors:u.installed.dataSectors),
                        getString(R.string.native_plan_efi,i!=null?i.efiStart:u.installed.efiStart,
                                i!=null?i.efiSectors:u.installed.efiSectors),
                        getString(R.string.native_plan_reserved,i!=null?i.reservedTailSectors:u.installed.reservedTailSectors),
                        getString(R.string.native_ventoy_version,u!=null?u.installed.version:
                                getString(R.string.native_plan_installed_not_applicable)),
                        getString(R.string.native_plan_target_version,approval.targetVersion),
                        getString(R.string.native_plan_target_secure_boot,getString(secure?
                                R.string.native_secure_boot_enabled:R.string.native_secure_boot_disabled)),
                        getString(i!=null?R.string.native_plan_install_warning:R.string.native_plan_update_warning),
                        getString(R.string.native_plan_read_only));

    }

    enum NativeOutcome {FAILED, REVIEWED, CANCELLED, DISCONNECTED, EXPIRED, PARTIAL_FAILURE}

    String nativeOutcomeMessage(NativeOutcome outcome,String detail){
        switch(outcome){
            case REVIEWED:return getString(R.string.native_plan_reviewed);
            case CANCELLED:return getString(R.string.native_plan_cancelled);
            case DISCONNECTED:return getString(R.string.native_plan_disconnected);
            case EXPIRED:return getString(R.string.native_plan_expired);
            case PARTIAL_FAILURE:return getString(R.string.native_operation_partial_failure,
                    getString(R.string.native_operation_failed,detail));
            default:return getString(R.string.native_operation_failed,detail);
        }
    }

    String typedNativeFailureMessage(VentoyDeviceController.NativeFailureReason reason,
            String detail,boolean changed,boolean reviewed,boolean cancelled){
        String message;
        switch(reason){
            case CONFIRMATION_REJECTED:
                message=getString(reviewed?R.string.native_plan_reviewed:
                        cancelled?R.string.native_plan_cancelled:R.string.native_operation_preview_only);
                break;
            case CONFIRMATION_EXPIRED: message=getString(R.string.native_plan_expired);break;
            case CANCELLED: message=getString(R.string.native_plan_cancelled);break;
            case DISCONNECTED: message=getString(R.string.native_plan_disconnected);break;
            case PERMISSION_LOST: message=getString(R.string.usb_permission_lost);break;
            case ASSET_AUTHENTICATION: message=getString(R.string.install_assets_unavailable,detail);break;
            case PRODUCTION_DISABLED: message=getString(R.string.native_production_disabled);break;
            default: message=getString(R.string.native_operation_failed,detail);break;
        }
        return changed || reason==VentoyDeviceController.NativeFailureReason.PARTIAL_FAILURE?
                getString(R.string.native_operation_partial_failure,message):message;
    }

    private boolean nativeReady(){
        return supportedLayoutReady() && nativeAssetsReady;
    }

    void chooseNativeSecureBoot(UsbDevice device,long bytes,
            VentoyDiskLayout.Scheme scheme,long reserve){
        final long generation = selectionGeneration;
        String title = scheme == null && inspectedNative != null
                ? getString(R.string.update_target_configuration, inspectedNative.version,
                        getString(inspectedNative.secureBoot == NativeVentoyBridge.SecureBootStatus.ENABLED
                                ? R.string.native_secure_boot_enabled :
                                inspectedNative.secureBoot == NativeVentoyBridge.SecureBootStatus.DISABLED
                                        ? R.string.native_secure_boot_disabled : R.string.native_secure_boot_unknown))
                : getString(R.string.native_target_secure_boot);
        optionsDialog = new AlertDialog.Builder(this).setTitle(title)
                .setItems(new String[]{getString(R.string.native_secure_boot_enable_option),getString(R.string.native_secure_boot_disable_option)},(dialog,which)->{
                    if(nativeReady() && currentSelection(device, bytes, generation))
                        startNativePreview(device,bytes,scheme,reserve,which==0);
                }).setNegativeButton(android.R.string.cancel,null).show();
    }

    void startNativePreview(UsbDevice device,long bytes,
            VentoyDiskLayout.Scheme scheme,long reserve,boolean secure){
        if(!nativeReady() || !device.equals(selected) || bytes!=inspectedCapacity
                || (scheme == null && inspectedNative == null)) return;
        NativeVentoyBridge.InstallationConfiguration config=null;
        try {
            if(scheme!=null) config=nativeConfiguration(scheme,reserve,secure);
        } catch(RuntimeException e){status.setText(getString(R.string.native_invalid_configuration,e.getMessage()));return;}
        final long generation=++nativeGeneration;
        nativeOperation=true;inspecting=true;
        updatePreviewControls();refresh.setEnabled(false);inspectButton.setEnabled(false);
        RadioGroup group=(RadioGroup)deviceList.getChildAt(0);
        for(int i=0;i<group.getChildCount();i++) group.getChildAt(i).setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        if(liveInstallation != null) liveInstallation.dismiss();
        liveInstallation=new OperationProgressDialog.Live(this, scheme == null, true, controller::cancelInstallation);
        final NativeVentoyBridge.InstallationConfiguration requested=config;
        VentoyDeviceController.NativeCallback callback=new VentoyDeviceController.NativeCallback(){
            private boolean reviewed, cancelled;
            private boolean current(){return !destroyed && nativeOperation && generation==nativeGeneration;}
            public void onPlan(VentoyDeviceController.NativeApproval approval){
                if(!current() || !activityStarted || topologyChanged || !device.equals(selected) || bytes!=inspectedCapacity){
                    controller.approveNative(approval,false);return;
                }
                NativeVentoyBridge.InstallationPlan i=approval.installation;
                NativeVentoyBridge.UpdatePlan u=approval.update;
                if((i==null)==(u==null)){controller.approveNative(approval,false);return;}
                long sectors=i!=null?i.diskSectors:u.diskSectors;
                if(bytes%512!=0 || sectors!=bytes/512){
                    controller.approveNative(approval,false);return;
                }
                String message=formatNativePlan(device,bytes,requested,secure,approval);
                nativeConfirmation=new AlertDialog.Builder(MainActivity.this)
                        .setTitle(getString(R.string.native_plan_title)).setMessage(message)
                        .setPositiveButton(getString(R.string.native_plan_review_complete),(d,w)->{
                            if(current()){reviewed=true;controller.approveNative(approval,false);}
                        }).setNegativeButton(android.R.string.cancel,(d,w)->{if(current()){cancelled=true;controller.approveNative(approval,false);}})
                        .setOnCancelListener(d->{if(current()){cancelled=true;controller.approveNative(approval,false);}}).create();
                nativeConfirmation.show();
                final AlertDialog dialog=nativeConfirmation;
                nativeHandler.post(new Runnable(){
                    @Override public void run(){
                        if(!current() || !activityStarted || nativeConfirmation!=dialog || !dialog.isShowing()) return;
                        long remaining=controller.remainingConfirmationMillis(approval);
                        if(remaining<=0){
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                            dialog.setTitle(getString(R.string.native_plan_expired));
                            controller.approveNative(approval,false);
                            return;
                        }
                        dialog.setTitle(getString(R.string.native_plan_countdown,
                                (remaining + 999) / 1000));
                        nativeHandler.postDelayed(this,Math.min(250L,remaining));
                    }
                });
            }
            public void onProgress(String stage){
                if(current() && activityStarted && liveInstallation!=null) liveInstallation.stage(stage);
            }
            public void onSuccess(){finish(false,getString(R.string.native_operation_unexpected_success));}
            public void onFailure(String message,boolean changed){
                onFailure(VentoyDeviceController.NativeFailureReason.EXECUTION,message,changed);
            }
            @Override public void onFailure(VentoyDeviceController.NativeFailureReason reason,
                    String message,boolean changed){
                if(!current()) return;
                if(reason==VentoyDeviceController.NativeFailureReason.ASSET_AUTHENTICATION){
                    nativeAssetsReady=false;
                    nativeAssetStatus.setText(R.string.native_assets_unavailable);
                }
                finish(false,typedNativeFailureMessage(reason,message,changed,reviewed,cancelled));
            }
            private void finish(boolean changed,String message){
                if(!current()) return;
                if(nativeConfirmation!=null){nativeConfirmation.dismiss();nativeConfirmation=null;}
                if(liveInstallation!=null){
                    if(activityStarted) liveInstallation.finishPreview(message);
                    else { liveInstallation.dismiss(); liveInstallation=null; }
                }
                nativeOperation=false;
                clearDetails();finishInspection();
                status.setText(changed?getString(R.string.native_operation_partial_failure,message):message);
            }
        };
        if(config!=null) controller.prepareNativeInstall(device,config,callback);
        else controller.prepareNativeUpdate(device,secure,callback);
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
        nativeGeneration++;
        nativeHandler.removeCallbacksAndMessages(null);
        if(nativeConfirmation!=null) nativeConfirmation.dismiss();
        if(optionsDialog!=null) optionsDialog.dismiss();
        if (liveInstallation != null) liveInstallation.dismiss();
        if (monitor != null) monitor.close();
        if (controller != null) controller.close();
        super.onDestroy();
    }
}
