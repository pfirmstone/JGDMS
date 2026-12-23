/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.river.outrigger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;
import java.security.AccessController;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import net.jini.config.Configuration;
import net.jini.security.ProxyPreparer;
import net.jini.space.JavaSpace;
import org.junit.After;
import org.junit.Test;

/**
 * The {@link Notifier} has a fixed number of delivery slots, and the operation
 * journal waits, without limit, for a free one. So each delivery must give its
 * slot back exactly once, whether or not the executor ever runs it.
 */
public class NotifierDeliverySlotTest {

    private static final int SLOTS = Notifier.MAX_PENDING_EVENTS;
    /** How long calls that should not wait are given. */
    private static final long CALL_MILLIS = 10000;

    /** What the executor does with a delivery; a case sets it. */
    private volatile Consumer<Runnable> execute = Runnable::run;
    private Notifier notifier;
    /* A daemon: a caller left waiting for a slot takes no notice of an
     * interrupt and must not keep the JVM.
     */
    private final ExecutorService caller = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "enqueuing");
        t.setDaemon(true);
        return t;
    });

    @After
    public void stop() {
        caller.shutdown();
        if (notifier != null) notifier.terminate();
    }

    private void start() throws Exception {
        final ExecutorService executor = new AbstractExecutorService() {
            @Override
            public void execute(Runnable delivery) { execute.accept(delivery); }
            @Override
            public void shutdown() {}
            @Override
            public List<Runnable> shutdownNow() { return Collections.emptyList(); }
            @Override
            public boolean isShutdown() { return false; }
            @Override
            public boolean isTerminated() { return false; }
            @Override
            public boolean awaitTermination(long time, TimeUnit unit) { return false; }
        };
        // Every entry the notifier reads is its executor.
        final Configuration config = (Configuration) Proxy.newProxyInstance(
                Configuration.class.getClassLoader(), new Class<?>[] { Configuration.class },
                (proxy, method, args) -> executor);
        final JavaSpace source = (JavaSpace) Proxy.newProxyInstance(
                JavaSpace.class.getClassLoader(), new Class<?>[] { JavaSpace.class },
                (proxy, method, args) -> null);
        notifier = new Notifier(source, null, config);
    }

    /** A sender that runs {@code send} when the event is sent. */
    private static EventSender sender(Runnable send) {
        return new EventSender() {
            @Override
            public void sendEvent(JavaSpace space, long now, ProxyPreparer preparer) {
                send.run();
            }
            @Override
            public void cancelRegistration() {}
        };
    }

    private void enqueue(EventSender sender) {
        notifier.enqueueDelivery(sender, AccessController.getContext());
    }

    /** Runs the calls on another thread, and fails if they do not return. */
    private void assertReturns(String message, Runnable calls) throws Exception {
        final Future<?> done = caller.submit(calls);
        try {
            done.get(CALL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            fail(message);
        }
    }

    @Test
    public void aDeliveryTheExecutorRejectsGivesItsSlotBack() throws Exception {
        start();
        execute = delivery -> { throw new RejectedExecutionException("full"); };
        final AtomicInteger rejected = new AtomicInteger();
        assertReturns("a rejected delivery kept its slot", () -> {
            for (int i = 0; i <= SLOTS; i++) {
                try {
                    enqueue(sender(() -> {}));
                } catch (RejectedExecutionException e) {
                    rejected.incrementAndGet();
                }
            }
        });
        assertEquals("every rejection reaches the caller", SLOTS + 1, rejected.get());

        execute = Runnable::run;
        final AtomicInteger sent = new AtomicInteger();
        assertReturns("no slot for a delivery the executor takes",
                () -> enqueue(sender(sent::incrementAndGet)));
        assertEquals(1, sent.get());
    }

    @Test
    public void aDeliveryDroppedAfterTerminateGivesItsSlotBack() throws Exception {
        start();
        notifier.terminate();
        // terminate() frees SLOTS more, so this many calls need them all back.
        assertReturns("a dropped delivery kept its slot", () -> {
            for (int i = 0; i <= 2 * SLOTS; i++) {
                enqueue(sender(() -> fail("sent after terminate()")));
            }
        });
    }

    @Test
    public void anExecutorRunningOnTheCallerGivesEachSlotBackOnce() throws Exception {
        start();
        // The task gives its slot back, and then execute throws what it threw.
        final Error thrown = new Error("stand-in");
        assertReturns("the deliveries on the caller's thread did not return", () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    enqueue(sender(() -> { throw thrown; }));
                    fail("execute did not throw");
                } catch (Error e) {
                    if (e != thrown) throw e;
                }
            }
        });

        // Now the executor takes deliveries and never runs them.
        final List<Runnable> accepted =
                Collections.synchronizedList(new ArrayList<Runnable>());
        execute = accepted::add;
        final Future<?> calls = caller.submit(() -> {
            for (int i = 0; i <= SLOTS; i++) enqueue(sender(() -> {}));
        });
        final long end = System.currentTimeMillis() + CALL_MILLIS;
        while (accepted.size() < SLOTS && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        try {
            calls.get(500, TimeUnit.MILLISECONDS);
            fail(new StringBuilder().append("more deliveries outstanding than there are ")
                    .append("slots: ").append(accepted.size()).toString());
        } catch (java.util.concurrent.TimeoutException expected) {
            // the call after the last slot waits
        }
        assertEquals(SLOTS, accepted.size());
        notifier.terminate();
        calls.get(CALL_MILLIS, TimeUnit.MILLISECONDS);
        assertTrue(calls.isDone());
    }
}
