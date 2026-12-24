package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

public class UsbOperationLeaseTest {
    @Test public void secondOwnerWaitsForRelease() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<Boolean> result;
            try (UsbOperationLease first = new UsbOperationLease()) {
                result = executor.submit(() -> {
                    started.countDown();
                    try (UsbOperationLease second = new UsbOperationLease()) { return true; }
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
            }
            assertTrue(result.get(5, TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
    }

    @Test public void interruptedWaitDoesNotAcquireOwnership() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (UsbOperationLease first = new UsbOperationLease()) {
            Thread waiter = new Thread(() -> {
                started.countDown();
                try (UsbOperationLease second = new UsbOperationLease()) {
                    failure.set(new AssertionError("Unexpected ownership"));
                } catch (java.io.IOException expected) {
                    if (!Thread.currentThread().isInterrupted())
                        failure.set(new AssertionError("Interrupt flag lost"));
                } catch (Throwable t) { failure.set(t); }
            });
            waiter.setDaemon(true);
            waiter.start();
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                waiter.interrupt();
                waiter.join(5000);
                assertFalse(waiter.isAlive());
                assertNull(failure.get());
            } finally { waiter.interrupt(); }
        }
        ExecutorService recovery = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> next = recovery.submit(() -> {
                try (UsbOperationLease lease = new UsbOperationLease()) { return true; }
            });
            assertTrue(next.get(5, TimeUnit.SECONDS));
        } finally { recovery.shutdownNow(); }
    }

    @Test public void failureReleasesOwnershipForAnotherThread() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            assertThrows(java.io.IOException.class, () -> {
                try (UsbOperationLease lease = new UsbOperationLease()) {
                    throw new java.io.IOException("Simulated transport failure");
                }
            });
            Future<Boolean> next = executor.submit(() -> {
                try (UsbOperationLease lease = new UsbOperationLease()) { return true; }
            });
            assertTrue(next.get(5, TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
    }
}
