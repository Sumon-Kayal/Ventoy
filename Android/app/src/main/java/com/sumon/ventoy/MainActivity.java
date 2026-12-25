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
    private AlertDialog nativeConfirmation;
    private Button nativeInstallPreview, nativeUpdatePreview;
    private TextView nativeAssetStatus;
    private boolean nativeAssetsReady, nativeOperation;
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
        controller = createDeviceController();
        if (getPreferences(MODE_PRIVATE).getBoolean("installation_pending", false)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.install_progress_title)
                    .setMessage(R.string.previous_install_incomplete)
                    .setPositiveButton(android.R.string.ok, null).show();
        }
        monitor = new UsbConnectionMonitor(this, () -> {
            topologyChanged = true;
            if (nativeOperation) controller.cancelInstallation();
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
        nativeAssetStatus=text(layout,getString(R.string.native_assets_checking),14);
        nativeInstallPreview=button(layout,getString(R.string.native_install_preflight));
        nativeUpdatePreview=button(layout,getString(R.string.native_update_preflight));
        nativeInstallPreview.setEnabled(false);
        nativeUpdatePreview.setEnabled(false);
        nativeInstallPreview.setOnClickListener(v -> {
            if(!nativeReady()) return;
            UsbDevice target=selected;
            long bytes=inspectedCapacity;
            InstallOptionsDialog.show(this,bytes,(scheme,reserve)->{
                if(!nativeReady() || !target.equals(selected) || bytes!=inspectedCapacity) return;
                chooseNativeSecureBoot(target,bytes,scheme,reserve);
            });
        });
        nativeUpdatePreview.setOnClickListener(v -> {
            if(nativeReady() && inspectedNative!=null)
                chooseNativeSecureBoot(selected,inspectedCapacity,null,0);
        });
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
        checkNativeAssets(available -> {
            nativeHandler.post(() -> {
                if(destroyed) return;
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
        inspectedNative=null;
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
        nativeInstallPreview.setEnabled(ready && nativeAssetsReady);
        nativeUpdatePreview.setEnabled(ready && nativeAssetsReady && inspectedNative!=null);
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
                inspectedNative=metadata;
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
                Math.multiplyExact(reserve,2048L),false,secure,0,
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
        return !destroyed && !inspecting && !topologyChanged && nativeAssetsReady &&
                selected!=null && inspectedCapacity>0;
    }

    void chooseNativeSecureBoot(UsbDevice device,long bytes,
            VentoyDiskLayout.Scheme scheme,long reserve){
        new AlertDialog.Builder(this).setTitle(getString(R.string.native_target_secure_boot))
                .setItems(new String[]{getString(R.string.native_secure_boot_enable_option),getString(R.string.native_secure_boot_disable_option)},(dialog,which)->{
                    if(nativeReady() && device.equals(selected) && bytes==inspectedCapacity)
                        startNativePreview(device,bytes,scheme,reserve,which==0);
                }).setNegativeButton(android.R.string.cancel,null).show();
    }

    void startNativePreview(UsbDevice device,long bytes,
            VentoyDiskLayout.Scheme scheme,long reserve,boolean secure){
        if(!nativeReady() || !device.equals(selected) || bytes!=inspectedCapacity) return;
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
        liveInstallation=new OperationProgressDialog.Live(this,controller::cancelInstallation);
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
                        dialog.setTitle(getString(R.string.native_plan_title)+" ("+
                                java.text.NumberFormat.getIntegerInstance().format((remaining+999)/1000)+" s)");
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
                if(liveInstallation!=null){liveInstallation.dismiss();liveInstallation=null;}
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
        if (liveInstallation != null) liveInstallation.dismiss();
        if (monitor != null) monitor.close();
        if (controller != null) controller.close();
        super.onDestroy();
    }
}
