package com.sumon.ventoy;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.util.ArrayList;
import java.util.List;

public final class UsbDeviceManager {
    private final UsbManager manager;

    public UsbDeviceManager(Context context) {
        manager = context.getSystemService(UsbManager.class);
        if (manager == null) throw new IllegalStateException("USB host unavailable");
    }

    public List<UsbDevice> listSupportedDevices() {
        List<UsbDevice> devices = new ArrayList<>();
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (findStorageInterface(device) != null) devices.add(device);
        }
        return devices;
    }

    public boolean hasPermission(UsbDevice device) {
        return manager.hasPermission(device);
    }

    public static UsbInterface findStorageInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface iface = device.getInterface(i);
            // SCSI transparent command set, Bulk-Only Transport.
            if (iface.getInterfaceClass() != UsbConstants.USB_CLASS_MASS_STORAGE
                    || iface.getInterfaceSubclass() != 0x06
                    || iface.getInterfaceProtocol() != 0x50) continue;
            if (findBulkEndpoint(iface, UsbConstants.USB_DIR_IN) != null
                    && findBulkEndpoint(iface, UsbConstants.USB_DIR_OUT) != null) return iface;
        }
        return null;
    }

    public static UsbEndpoint findBulkEndpoint(UsbInterface iface, int direction) {
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint endpoint = iface.getEndpoint(i);
            if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK
                    && endpoint.getDirection() == direction) return endpoint;
        }
        return null;
    }
}
