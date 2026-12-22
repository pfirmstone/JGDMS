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

import static org.apache.river.outrigger.EntryRepMalformedBodyRegressionTest.stubServer;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.rmi.NoSuchObjectException;
import java.rmi.RemoteException;
import java.security.AccessController;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import net.jini.core.transaction.server.TransactionConstants;
import net.jini.core.transaction.server.TransactionManager;
import net.jini.security.ProxyPreparer;

/**
 * A space that has voted {@code PREPARED} must keep asking the transaction
 * manager how the transaction ended: only the manager's commit or abort
 * settles it, and until then the transaction holds its entries.
 *
 * <p>So a transaction recovered from the log in that state must be handed to
 * the monitor at start-up, and its monitor task must survive every failure to
 * reach the manager (the proxy cannot be unpacked or prepared, the manager
 * refuses the question, a class is missing): the manager may be restarted, or
 * the configuration repaired, later. A monitor task that ends is not replaced,
 * because the transaction keeps it.
 *
 * <p>Runtime tier: fast.
 */
public class TxnMonitorRecoveredPreparedTest {

    private static final long TXN_ID = 7L;

    /**
     * Prepares the recovered manager proxy: throws what it is told to, or
     * hands the proxy back.
     */
    private static final class Preparer implements ProxyPreparer {
        volatile Throwable failure;
        volatile Runnable whenAsked = () -> { };
        final AtomicInteger asked = new AtomicInteger();

        Preparer(Throwable failure) {
            this.failure = failure;
        }

        public Object prepareProxy(Object proxy) throws RemoteException {
            asked.incrementAndGet();
            whenAsked.run();
            if (failure == null) {
                return proxy;
            }
            if (failure instanceof RemoteException) {
                throw (RemoteException) failure;
            }
            if (failure instanceof RuntimeException) {
                throw (RuntimeException) failure;
            }
            throw (Error) failure;
        }
    }

    /** A manager whose {@code getState} fails as told. */
    private static TransactionManager manager(Throwable getStateFailure, AtomicInteger asked) {
        return (TransactionManager) Proxy.newProxyInstance(
                TransactionManager.class.getClassLoader(),
                new Class<?>[] {TransactionManager.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "manager";
                        case "getState":
                            asked.incrementAndGet();
                            throw (RuntimeException) getStateFailure;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static void set(Class<?> owner, Object target, String field, Object value)
            throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object get(Class<?> owner, Object target, String field) throws Exception {
        Field f = owner.getDeclaredField(field);
        f.setAccessible(true);
        return f.get(target);
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        return type.cast(unsafe.getClass().getMethod("allocateInstance", Class.class)
                .invoke(unsafe, type));
    }

    private static TxnMonitor monitorOf(OutriggerServerImpl space) throws Exception {
        TxnMonitor monitor = allocate(TxnMonitor.class);
        set(TxnMonitor.class, monitor, "space", space);
        set(TxnMonitor.class, monitor, "pending", new LinkedList<Object>());
        return monitor;
    }

    /** A recovered transaction: its manager proxy is stored but not yet prepared. */
    private static Txn recoveredTxn(StorableReference manager) throws Exception {
        Txn txn = new Txn(1L);
        set(Txn.class, txn, "trm", manager);
        set(Txn.class, txn, "trId", Long.valueOf(TXN_ID));
        set(Txn.class, txn, "state", Integer.valueOf(TransactionConstants.PREPARED));
        return txn;
    }

    private static StorableReference stored(Object proxy) throws Exception {
        StorableReference reference = new StorableReference();
        set(StorableReference.class, reference, "obj", proxy);
        return reference;
    }

    /** A recovered PREPARED transaction and its monitor task on its second attempt. */
    private static final class Rig {
        final Preparer preparer;
        final Txn txn;
        final TxnMonitorTask task;
        final AtomicInteger managerAsked;

        Rig(Throwable preparerFailure, Throwable getStateFailure) throws Exception {
            this(preparerFailure, getStateFailure, null, new AtomicInteger());
        }

        /** {@code asked} counts the questions that reach a manager of the caller's making. */
        Rig(Throwable preparerFailure, Throwable getStateFailure, StorableReference reference,
                AtomicInteger asked) throws Exception {
            managerAsked = asked;
            preparer = new Preparer(preparerFailure);
            OutriggerServerImpl space = stubServer();
            set(OutriggerServerImpl.class, space, "recoveredTransactionManagerPreparer", preparer);
            txn = recoveredTxn(reference != null ? reference
                    : stored(manager(getStateFailure, managerAsked)));
            task = new TxnMonitorTask(txn, monitorOf(space), null, null,
                    AccessController.getContext());
            Field attempt = task.getClass().getSuperclass().getDeclaredField("attempt");
            attempt.setAccessible(true);
            ((AtomicInteger) attempt.get(task)).set(1);
        }

        /** The task keeps the prepared transaction, and tries again the next time. */
        void assertKept() throws Exception {
            final int before = preparer.asked.get() + managerAsked.get();
            assertFalse("a prepared transaction must stay monitored", task.tryOnce());
            assertTrue("the manager was not asked",
                    preparer.asked.get() + managerAsked.get() > before);
            final int after = preparer.asked.get() + managerAsked.get();
            assertFalse("and still be monitored at the next attempt", task.tryOnce());
            assertTrue("the manager was not asked again",
                    preparer.asked.get() + managerAsked.get() > after);
        }
    }

    @Test
    public void aPreparedTransactionWhoseManagerIsGoneIsKept() throws Exception {
        new Rig(new NoSuchObjectException("gone"), null).assertKept();
    }

    @Test
    public void aPreparedTransactionWhoseProxyCannotBePreparedIsKept() throws Exception {
        new Rig(new SecurityException("not trusted"), null).assertKept();
    }

    @Test
    public void aPreparedTransactionWhoseProxyCannotBeUnmarshalledIsKept() throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        StorableReference corrupt = new StorableReference() {
            @Override
            public synchronized Object get(ProxyPreparer preparer) throws IOException {
                asked.incrementAndGet();
                throw new IOException("corrupt");
            }
        };
        new Rig(null, null, corrupt, asked).assertKept();
    }

    /** A codebase that is down surfaces as a LinkageError, an Error, not an Exception. */
    @Test
    public void aPreparedTransactionWhoseManagerClassIsMissingIsKept() throws Exception {
        new Rig(new NoClassDefFoundError("down"), null).assertKept();
    }

    /** The proxy is prepared, and the manager then refuses the question. */
    @Test
    public void aPreparedTransactionWhoseManagerRefusesTheQuestionIsKept() throws Exception {
        new Rig(null, new SecurityException("access denied")).assertKept();
    }

    /** The control: one that is no longer prepared when the proxy fails is not polled. */
    @Test
    public void aTransactionThatCommittedWhileTheProxyWasPreparedIsDropped() throws Exception {
        Rig rig = new Rig(new NoSuchObjectException("gone"), null);
        rig.preparer.whenAsked = () -> {
            try {
                set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.COMMITTED));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        assertTrue(rig.task.tryOnce());
    }

    /**
     * The control: nothing is kept for a transaction that has ended, so a
     * failure there is not hidden.
     */
    @Test(expected = NoClassDefFoundError.class)
    public void aFailureForATransactionThatCommittedIsNotHidden() throws Exception {
        Rig rig = new Rig(new NoClassDefFoundError("down"), null);
        rig.preparer.whenAsked = () -> {
            try {
                set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.COMMITTED));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        rig.task.tryOnce();
    }

    /** A moment of low memory is no reason to stop asking: the entries stay held. */
    @Test
    public void aPreparedTransactionIsKeptThroughAVirtualMachineError() throws Exception {
        new Rig(new OutOfMemoryError("heap"), null).assertKept();
    }

    /**
     * An ended task is not replaced: when the space later votes PREPARED the
     * monitor hands out the same task. So an active transaction keeps its
     * task through an unexpected failure too.
     */
    @Test
    public void anActiveTransactionIsKeptThroughAnUnexpectedFailure() throws Exception {
        Rig rig = new Rig(null, new SecurityException("access denied"));
        set(Txn.class, rig.txn, "state", Integer.valueOf(TransactionConstants.ACTIVE));
        rig.assertKept();
    }

    /**
     * Start-up: the recovered transactions must reach the monitor. The monitor
     * reads what it is given on its own thread, after recovery has cleared its
     * list, so what it is given must not be that list.
     */
    @Test
    public void everyRecoveredTransactionIsHandedToTheMonitor() throws Exception {
        OutriggerServerImpl space = stubServer();
        set(OutriggerServerImpl.class, space, "txnTable", new TxnTable(null));
        Map<Long, Txn> recovered = new ConcurrentHashMap<Long, Txn>();
        set(OutriggerServerImpl.class, space, "recoveredTxns", recovered);
        TxnMonitor monitor = monitorOf(space);
        set(OutriggerServerImpl.class, space, "txnMonitor", monitor);

        List<Txn> expected = new ArrayList<Txn>();
        for (long i = 1; i <= 3; i++) {
            Txn txn = new Txn(i);
            set(Txn.class, txn, "trm",
                    stored(manager(new SecurityException("unused"), new AtomicInteger())));
            set(Txn.class, txn, "trId", Long.valueOf(i));
            set(Txn.class, txn, "state", Integer.valueOf(TransactionConstants.PREPARED));
            recovered.put(Long.valueOf(i), txn);
            expected.add(txn);
        }

        Method recoverTxns = OutriggerServerImpl.class.getDeclaredMethod("recoverTxns");
        recoverTxns.setAccessible(true);
        recoverTxns.invoke(space);
        assertTrue(recovered.isEmpty());

        // What the monitor thread would iterate now.
        List<Txn> handed = new ArrayList<Txn>();
        for (Object toMonitor : (LinkedList<?>) get(TxnMonitor.class, monitor, "pending")) {
            Field txns = toMonitor.getClass().getDeclaredField("txns");
            txns.setAccessible(true);
            handed.addAll((Collection<Txn>) txns.get(toMonitor));
        }
        assertEquals("the recovered transactions were not handed to the monitor",
                expected.size(), handed.size());
        assertTrue(handed.containsAll(expected));
    }
}
