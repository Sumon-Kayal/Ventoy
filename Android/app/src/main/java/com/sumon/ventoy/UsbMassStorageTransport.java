package com.sumon.ventoy;

import android.hardware.usb.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class UsbMassStorageTransport implements AutoCloseable {
    private final UsbDeviceConnection connection;
    private final UsbInterface iface;
    private final UsbEndpoint in, out;
    private int tag;
    private boolean closed;
    private static final int TIMEOUT = 5000;

    public UsbMassStorageTransport(UsbManager manager, UsbDevice device) throws IOException {
        iface = UsbDeviceManager.findStorageInterface(device);
        if (iface == null || !manager.hasPermission(device)) throw new IOException("Unsupported or unauthorized device");
        in = UsbDeviceManager.findBulkEndpoint(iface, UsbConstants.USB_DIR_IN);
        out = UsbDeviceManager.findBulkEndpoint(iface, UsbConstants.USB_DIR_OUT);
        connection = manager.openDevice(device);
        if (connection == null) throw new IOException("Cannot open USB device");
        if (!connection.claimInterface(iface, false)) {
            connection.close();
            throw new IOException("USB interface is busy");
        }
    }

    public synchronized byte[] readCommand(byte[] cdb, int length) throws IOException {
        if (closed) throw new IOException("Transport closed");
        if (cdb == null || cdb.length < 1 || cdb.length > 16 || length < 0 || length > 16384)
            throw new IllegalArgumentException("Invalid command");
        int opcode = cdb[0] & 255;
        if (opcode != 0x12 && opcode != 0x03 && opcode != 0x25 && opcode != 0x28 && opcode != 0x00)
            throw new IllegalArgumentException("Only supported read-only commands allowed");
        int current = ++tag;
        ByteBuffer cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
        cbw.putInt(0x43425355).putInt(current).putInt(length);
        cbw.put((byte) 0x80).put((byte) 0).put((byte) cdb.length).put(cdb);
        try {
            if (connection.bulkTransfer(out, cbw.array(), 31, TIMEOUT) != 31)
                throw new IOException("CBW transfer failed");
            byte[] data = new byte[length];
            int received = length == 0 ? 0 : connection.bulkTransfer(in, data, length, TIMEOUT);
            if (received < 0) throw new IOException("Data transfer failed");
            byte[] status = new byte[13];
            if (connection.bulkTransfer(in, status, 13, TIMEOUT) != 13)
                throw new IOException("CSW transfer failed");
            ByteBuffer csw = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN);
            if (csw.getInt() != 0x53425355 || csw.getInt() != current)
                throw new IOException("Invalid CSW");
            long residue = Integer.toUnsignedLong(csw.getInt());
            int code = csw.get() & 255;
            if (code != 0 || residue != length - received)
                throw new IOException("SCSI command failed or invalid residue");
            return java.util.Arrays.copyOf(data, received);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try { connection.releaseInterface(iface); }
        finally { connection.close(); }
    }
}
