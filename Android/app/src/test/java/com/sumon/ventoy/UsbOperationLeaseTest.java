package com.sumon.ventoy;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

public class UsbOperationLeaseTest {
    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.WAITING) {
            if (System.nanoTime() - deadline >= 0 || !thread.isAlive())
                throw new AssertionError("Waiter did not block");
            Thread.sleep(1);
        }
    }

    @Test public void secondOwnerWaitsForRelease() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        try {
            Future<Boolean> result;
            try (UsbOperationLease first = new UsbOperationLease()) {
                result = executor.submit(() -> {
                    worker.set(Thread.currentThread());
                    started.countDown();
                    try (UsbOperationLease second = new UsbOperationLease()) { return true; }
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                awaitWaiting(worker.get());
                assertFalse(result.isDone());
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
                awaitWaiting(waiter);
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
