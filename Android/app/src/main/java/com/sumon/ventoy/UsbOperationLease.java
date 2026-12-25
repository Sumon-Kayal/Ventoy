package com.sumon.ventoy;

final class UsbOperationLease implements AutoCloseable {
    private static final java.util.concurrent.locks.ReentrantLock LOCK =
            new java.util.concurrent.locks.ReentrantLock();
    UsbOperationLease() throws java.io.IOException {
        try {
            LOCK.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("USB operation cancelled while waiting for previous transport", e);
        }
    }
    @Override public void close() { LOCK.unlock(); }
}
