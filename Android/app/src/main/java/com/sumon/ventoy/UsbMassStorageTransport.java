package com.sumon.ventoy;

import android.hardware.usb.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class UsbMassStorageTransport implements AutoCloseable {
    interface BotIo extends AutoCloseable {
        int bulkOut(byte[] data, int length, int timeout);
        int bulkIn(byte[] data, int length, int timeout);
        int reset(int timeout);
        int clearHalt(boolean input, int timeout);
        @Override void close();
    }

    private final BotIo io;
    private final boolean writesEnabled;
    private final int maxLun;
    private final int lun;
    private int tag;
    private boolean closed;
    private static final int TIMEOUT = 5000;

    public UsbMassStorageTransport(UsbManager manager, UsbDevice device) throws IOException {
        this(manager, device, false);
    }

    UsbMassStorageTransport(UsbManager manager, UsbDevice device, boolean writesEnabled) throws IOException {
        this.writesEnabled = writesEnabled;
        UsbInterface iface = UsbDeviceManager.findStorageInterface(device);
        if (iface == null || !manager.hasPermission(device)) throw new IOException("Unsupported or unauthorized device");
        UsbEndpoint in = UsbDeviceManager.findBulkEndpoint(iface, UsbConstants.USB_DIR_IN);
        UsbEndpoint out = UsbDeviceManager.findBulkEndpoint(iface, UsbConstants.USB_DIR_OUT);
        if (in == null || out == null) throw new IOException("Missing bulk endpoints");
        UsbDeviceConnection connection = manager.openDevice(device);
        if (connection == null) throw new IOException("Cannot open USB device");
        boolean claimed = false;
        byte[] lunResponse = new byte[1];
        int reportedMaxLun;
        try {
            claimed = connection.claimInterface(iface, false);
            if (!claimed) throw new IOException("USB interface is busy");
            int result = connection.controlTransfer(0xa1, 0xfe, 0, iface.getId(),
                    lunResponse, lunResponse.length, TIMEOUT);
            // BOT permits a stalled GET MAX LUN on single-LUN devices.
            if (result < 0) reportedMaxLun = 0;
            else if (result == 1 && (lunResponse[0] & 0xff) <= 15)
                reportedMaxLun = lunResponse[0] & 0xff;
            else throw new IOException("Invalid GET MAX LUN response");
        } catch (IOException | RuntimeException failure) {
            if (claimed) {
                try { connection.releaseInterface(iface); }
                catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            }
            try { connection.close(); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        maxLun = reportedMaxLun;
        lun = 0;
        io = new BotIo() {
            public int bulkOut(byte[] data, int length, int timeout) {
                return connection.bulkTransfer(out, data, length, timeout);
            }
            public int bulkIn(byte[] data, int length, int timeout) {
                return connection.bulkTransfer(in, data, length, timeout);
            }
            public int reset(int timeout) {
                return connection.controlTransfer(0x21, 0xff, 0, iface.getId(), null, 0, timeout);
            }
            public int clearHalt(boolean input, int timeout) {
                // Use usbfs to reset both device halt and host data toggle.
                // The synchronized transport owns the open connection throughout.
                // Missing native support or ioctl failure still fails closed.
                return NativeUsbRecovery.clearHalt(connection.getFileDescriptor(),
                        (input ? in : out).getAddress());
            }
            public void close() {
                try { connection.releaseInterface(iface); }
                finally { connection.close(); }
            }
        };
    }

    UsbMassStorageTransport(BotIo io) {
        this(io, false);
    }

    UsbMassStorageTransport(BotIo io, boolean writesEnabled) {
        this(io, writesEnabled, 0, 0);
    }

    // Internal test seam; production device selection remains on LUN 0.
    UsbMassStorageTransport(BotIo io, boolean writesEnabled, int maxLun, int lun) {
        if (maxLun < 0 || maxLun > 15 || lun < 0 || lun > maxLun)
            throw new IllegalArgumentException("Invalid logical unit number");
        if (writesEnabled && lun != 0)
            throw new IllegalArgumentException("Writes to additional logical units disabled");
        this.io = java.util.Objects.requireNonNull(io);
        this.maxLun = maxLun;
        this.lun = lun;
        this.writesEnabled = writesEnabled;
    }

    // Commands remain restricted to LUN 0 until device selection supports LUNs.
    public int getMaxLun() { return maxLun; }
    public int getLun() { return lun; }

    public synchronized byte[] readCommand(byte[] cdb, int length) throws IOException {
        if (closed) throw new IOException("Transport closed");
        if (cdb == null || cdb.length < 1 || cdb.length > 16 || length < 0 || length > 16384)
            throw new IllegalArgumentException("Invalid command");
        // Snapshot the CDB before checking the read-only allowlist.
        cdb = cdb.clone();
        int opcode = cdb[0] & 255;
        int expectedLength;
        switch (opcode) {
            case 0x00: case 0x03: case 0x12: expectedLength = 6; break;
            case 0x25: case 0x28: expectedLength = 10; break;
            case 0x88: expectedLength = 16; break;
            case 0x9e:
                if (cdb.length != 16 || (cdb[1] & 255) != 0x10)
                    throw new IllegalArgumentException("Unsupported service action");
                expectedLength = 16; break;
            default: throw new IllegalArgumentException("Only supported read-only commands allowed");
        }
        if (cdb.length != expectedLength || (opcode == 0x00 ? length != 0 : length == 0))
            throw new IllegalArgumentException("Invalid CDB or transfer length");
        switch (opcode) {
            case 0x03:
                if (length != (cdb[4] & 255)) throw new IllegalArgumentException("REQUEST SENSE allocation mismatch");
                break;
            case 0x12:
                if (length != ((cdb[3] & 255) << 8 | (cdb[4] & 255)))
                    throw new IllegalArgumentException("INQUIRY allocation mismatch");
                break;
            case 0x25:
                if (length != 8) throw new IllegalArgumentException("READ CAPACITY(10) requires eight bytes");
                break;
            case 0x9e:
                if (Integer.toUnsignedLong(ByteBuffer.wrap(cdb).getInt(10)) != length)
                    throw new IllegalArgumentException("READ CAPACITY(16) allocation mismatch");
                break;
            case 0x28: case 0x88:
                validateBlockTransfer(cdb, length);
                break;
            default: break;
        }
        return execute(cdb, length, null);
    }

    synchronized void writeCommand(byte[] cdb, byte[] payload) throws IOException {
        if (closed) throw new IOException("Transport closed");
        if (!writesEnabled) throw new IOException("Write access disabled");
        if (cdb == null || (cdb.length != 10 && cdb.length != 16)
                || payload == null || payload.length == 0 || payload.length > 16384)
            throw new IllegalArgumentException("Invalid write command");
        cdb = cdb.clone();
        if (!((cdb.length == 10 && (cdb[0] & 255) == 0x2a)
                || (cdb.length == 16 && (cdb[0] & 255) == 0x8a)))
            throw new IllegalArgumentException("Unsupported write opcode");
        validateBlockTransfer(cdb, payload.length);
        execute(cdb, payload.length, payload.clone());
    }

    // Reject internally inconsistent transfer phases without contacting the device.
    // SCSI block count is encoded in the CDB, while BOT declares a byte length.
    private static void validateBlockTransfer(byte[] cdb, int length) {
        ByteBuffer encoded = ByteBuffer.wrap(cdb).order(ByteOrder.BIG_ENDIAN);
        long blocks = cdb.length == 10 ? Short.toUnsignedInt(encoded.getShort(7))
                : Integer.toUnsignedLong(encoded.getInt(10));
        if (blocks == 0 || length % blocks != 0)
            throw new IllegalArgumentException("Invalid block transfer count");
        long blockSize = length / blocks;
        if (blockSize < 512 || blockSize > 16384 || (blockSize & (blockSize - 1)) != 0)
            throw new IllegalArgumentException("Invalid block transfer size");
    }

    synchronized void synchronizeCache() throws IOException {
        if (closed) throw new IOException("Transport closed");
        if (!writesEnabled) throw new IOException("Write access disabled");
        byte[] cdb = new byte[10];
        cdb[0] = 0x35;
        execute(cdb, 0, null);
    }

    private byte[] execute(byte[] cdb, int length, byte[] payload) throws IOException {
        int current = ++tag;
        ByteBuffer cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
        cbw.putInt(0x43425355).putInt(current).putInt(length);
        cbw.put((byte) (length == 0 || payload != null ? 0 : 0x80)).put((byte) lun).put((byte) cdb.length).put(cdb);
        try {
            if (io.bulkOut(cbw.array(), 31, TIMEOUT) != 31)
                throw new IOException("CBW transfer failed");
            byte[] data = new byte[length];
            int received = length == 0 ? 0 : payload == null
                    ? io.bulkIn(data, length, TIMEOUT) : io.bulkOut(payload, length, TIMEOUT);
            if (received > length)
                throw new IOException("Invalid USB data transfer length");
            boolean dataFailed = received < 0;
            if (dataFailed) {
                clearHalt(payload == null);
                received = 0;
            }
            byte[] status = new byte[13];
            int statusLength = io.bulkIn(status, 13, TIMEOUT);
            if (statusLength < 0) {
                clearHalt(true);
                statusLength = io.bulkIn(status, 13, TIMEOUT);
            }
            if (statusLength != 13) throw new IOException("CSW transfer failed");
            ByteBuffer csw = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN);
            if (csw.getInt() != 0x53425355 || csw.getInt() != current)
                throw new IOException("Invalid CSW");
            long residue = Integer.toUnsignedLong(csw.getInt());
            int code = csw.get() & 255;
            if (residue > length || code > 1)
                throw new IOException("Invalid CSW residue or phase error");
            if (code == 1) throw new CommandFailedException();
            if (dataFailed || residue != length - received)
                throw new IOException("Incomplete data transfer or invalid residue");
            if (payload != null && (received != length || residue != 0))
                throw new IOException("Incomplete write; disk contents may have changed");
            return payload == null ? java.util.Arrays.copyOf(data, received) : new byte[0];
        } catch (CommandFailedException e) {
            throw e;
        } catch (IOException e) {
            try { resetRecovery(); }
            catch (IOException | RuntimeException recovery) {
                e.addSuppressed(recovery);
                try { close(); }
                catch (RuntimeException cleanup) { e.addSuppressed(cleanup); }
            }
            throw e;
        } catch (RuntimeException failure) {
            // A backend exception leaves the BOT phase uncertain.
            IOException error = new IOException("USB backend failed; transport closed", failure);
            try { close(); }
            catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    public static final class CommandFailedException extends IOException {
        public CommandFailedException() { super("SCSI command failed; REQUEST SENSE required"); }
    }

    private void clearHalt(boolean input) throws IOException {
        if (io.clearHalt(input, TIMEOUT) != 0)
            throw new IOException("Cannot clear endpoint halt");
    }

    private void resetRecovery() throws IOException {
        if (io.reset(TIMEOUT) != 0)
            throw new IOException("BOT reset failed");
        clearHalt(true);
        clearHalt(false);
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        io.close();
    }
}
