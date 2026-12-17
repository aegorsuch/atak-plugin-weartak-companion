package com.weartak.atak.weartak_companion.plugin;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class RouteCallbackDispatcherTest {
    @Test public void callbacksReturnWhileRouteAndScannerLocksAreInverted() throws Exception {
        Object scannerLock = new Object();
        Object routeLock = new Object();
        Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        List<String> delivered = new ArrayList<>();
        RouteCallbackDispatcher<String> dispatcher = new RouteCallbackDispatcher<>(tasks::add,
                (item, removed) -> {
                    synchronized (scannerLock) { delivered.add(item); }
                }, () -> {
                    synchronized (scannerLock) { delivered.add("refresh"); }
                });
        dispatcher.start();
        CountDownLatch routeHeld = new CountDownLatch(1);
        CountDownLatch scannerHeld = new CountDownLatch(1);
        CountDownLatch callbackReturned = new CountDownLatch(1);
        CountDownLatch scanReturned = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            synchronized (routeLock) {
                routeHeld.countDown();
                try {
                    if (!scannerHeld.await(2, TimeUnit.SECONDS)) return;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                dispatcher.onEvent("route", false);
                dispatcher.requestRefresh();
                callbackReturned.countDown();
            }
        });
        Thread scanner = new Thread(() -> {
            try {
                if (!routeHeld.await(2, TimeUnit.SECONDS)) return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            synchronized (scannerLock) {
                scannerHeld.countDown();
                synchronized (routeLock) { scanReturned.countDown(); }
            }
        });
        owner.setDaemon(true);
        scanner.setDaemon(true);
        owner.start();
        scanner.start();
        assertTrue("callback blocked on scanner lock", callbackReturned.await(3, TimeUnit.SECONDS));
        assertTrue("scanner blocked on route lock", scanReturned.await(3, TimeUnit.SECONDS));
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(Arrays.asList("route", "refresh"), delivered);
    }

    @Test public void coalescesRefreshAndDiscardsOldSubscriptionCallbacks() {
        Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        List<String> delivered = new ArrayList<>();
        RouteCallbackDispatcher<String> dispatcher = new RouteCallbackDispatcher<>(tasks::add,
                (item, removed) -> delivered.add(item + ":" + removed),
                () -> delivered.add("refresh"));
        dispatcher.start();
        dispatcher.onEvent("old", false);
        dispatcher.requestRefresh();
        dispatcher.stop();
        dispatcher.start();
        dispatcher.onEvent("new", true);
        dispatcher.onEvent("new", false);
        dispatcher.onEvent("new", true);
        dispatcher.requestRefresh();
        dispatcher.requestRefresh();
        assertEquals(4, tasks.size());
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(Arrays.asList("new:true", "refresh"), delivered);
    }

    @Test public void eventArrivingDuringDispatchIsNotLost() {
        Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        List<String> delivered = new ArrayList<>();
        @SuppressWarnings("unchecked")
        RouteCallbackDispatcher<String>[] dispatcher = new RouteCallbackDispatcher[1];
        dispatcher[0] = new RouteCallbackDispatcher<>(tasks::add, (item, removed) -> {
            delivered.add(item + ":" + removed);
            if (!removed) dispatcher[0].onEvent(item, true);
        }, () -> delivered.add("refresh"));
        dispatcher[0].start();
        dispatcher[0].onEvent("route", false);
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(Arrays.asList("route:false", "route:true", "refresh"), delivered);
    }
}
