/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package au.net.zeus.jgdms.der.stream;

import au.net.zeus.jgdms.der.DerInputLimits;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.stream.AnyFieldStreamAdmissionTest.Carrier;
import au.net.zeus.jgdms.der.stream.AnyFieldStreamAdmissionTest.Idle;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code AnyFieldStreamAdmissionTest} puts the wrapped NULL inside a {@code [1]} record item, which admission walks in the
 * decode direction on the stream's own table. A top-level collection, a top-level proxy and a proxy nested in a record are
 * walked by a second instance (the region verifier), in the encode direction, and a top-level array has an entry point of its
 * own. Each case here puts the wrapped NULL in an {@code Object} field that nothing reads, on one of those paths.
 */
class AnyWrappedNullRegionAdmissionTest {

    /** A proxy handler that declares an {@code Object} field and never reads it. */
    @AtomicSerial
    public static final class IdleHandler implements InvocationHandler {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] { new AtomicSerial.SerialForm("spare", Object.class) };
        }

        public static void serialize(AtomicSerial.PutArg arg, IdleHandler h) throws IOException {
            arg.put("spare", h.spare);
            arg.writeArgs();
        }

        final Object spare;

        IdleHandler(Object spare) {
            this.spare = spare;
        }

        public IdleHandler(AtomicSerial.GetArg arg) throws IOException {
            AnyFieldStreamAdmissionTest.BUILT.incrementAndGet();
            spare = null;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(proxy);
                case "equals":   return proxy == (args == null ? null : args[0]);
                case "toString": return "IdleHandler proxy";
                default:         return null;
            }
        }
    }

    /** The {@code any} encoding of the Integer 0x5A5A: tag {@code [3]}, two content octets. */
    private static final byte[] SHORT_MARKER = { (byte) 0x83, 0x02, 0x5A, 0x5A };
    /** {@code [20] EXPLICIT { NULL }}, the same length as {@link #SHORT_MARKER}. */
    private static final byte[] WRAPPED_NULL = { (byte) 0xB4, 0x02, 0x05, 0x00 };
    private static final Integer N = 0x5A5A;

    @BeforeEach
    void reset() {
        AnyFieldStreamAdmissionTest.BUILT.set(0);
    }

    private static byte[] streamOf(Object item) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeObject(item);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    /** Opens through a public constructor: full admission runs before it returns. */
    private static DerMarshalInputStream open(byte[] stream) throws IOException {
        ClassLoader cl = AnyWrappedNullRegionAdmissionTest.class.getClassLoader();
        return new DerMarshalInputStream(new ByteArrayInputStream(stream), new ResolutionContext(cl, false, cl),
                DerInputLimits.DEFAULT, DerStreamPolicy.BUILT_IN);
    }

    /** Reads every item with no admission; the failure, or null. */
    private static Throwable deliveryFailure(byte[] stream) {
        try {
            DerObjectStreamCodec c = new DerObjectStreamCodec();
            c.initReader(stream);
            while (c.available() > 0) {
                c.readObject();
            }
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static byte[] withMarkerReplaced(byte[] stream) {
        return withReplaced(stream, SHORT_MARKER, WRAPPED_NULL);
    }

    private static byte[] withReplaced(byte[] stream, byte[] marker, byte[] replacement) {
        assertEquals(marker.length, replacement.length, "the enclosing lengths stay true");
        int at = -1;
        for (int i = 0; i + marker.length <= stream.length; i++) {
            if (Arrays.equals(stream, i, i + marker.length, marker, 0, marker.length)) {
                assertEquals(-1, at, "the marker occurs once");
                at = i;
            }
        }
        assertTrue(at >= 0, "the marker is in the stream");
        byte[] bad = stream.clone();
        System.arraycopy(replacement, 0, bad, at, replacement.length);
        return bad;
    }

    private static Runnable proxyOver(Object spare) {
        return (Runnable) Proxy.newProxyInstance(AnyWrappedNullRegionAdmissionTest.class.getClassLoader(),
                new Class<?>[] { Runnable.class }, new IdleHandler(spare));
    }

    /** The item is admitted as written; with the marker replaced, delivery alone accepts it and admission refuses it. */
    private static void assertRefusedByTheWalk(int firstOctetOfTheItem, Object item) throws Exception {
        assertRefusedByTheWalk(firstOctetOfTheItem, streamOf(item));
    }

    private static void assertRefusedByTheWalk(int firstOctetOfTheItem, byte[] good) throws Exception {
        // 8F 01 01 is the version octet; the item follows it
        assertEquals(firstOctetOfTheItem, good[3] & 0xFF, "the item is the top-level form this case is about");
        open(good).close();
        byte[] bad = withMarkerReplaced(good);
        assertNull(deliveryFailure(bad), "delivery never decodes the field: it accepts the form");

        AnyFieldStreamAdmissionTest.BUILT.set(0);
        IOException refused = assertThrows(IOException.class, () -> open(bad));
        assertTrue(DerStreamAdmissionCharacterisationTest.chain(refused)
                .contains("StreamSchemaDedup: atomicSerialObject Any tag [20] must not wrap NULL"),
                () -> DerStreamAdmissionCharacterisationTest.chain(refused));
        assertEquals(0, AnyFieldStreamAdmissionTest.BUILT.get(), "admission builds nothing");
    }

    /** {@code [16]}: a top-level collection is a region, verified in the encode direction. */
    @Test
    void inARecordOfATopLevelCollection() throws Exception {
        // writeObject refuses a bare collection: a top-level collection is written with its token
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        c.writeCollection(new ArrayList<Object>(List.of(new Idle(1, N))), "list:any");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        assertRefusedByTheWalk(0xB0, bos.toByteArray());
    }

    /**
     * The other direction: nothing the encoder writes for an {@code Object} field is refused. Each value passes admission and
     * is read back, null where it was null and of the same size where it is a collection or a map.
     */
    @Test
    void everyFormTheEncoderWritesForAnObjectFieldIsAdmittedAndRead() throws Exception {
        Object[] values = {
            null, 7, "s", Thread.State.NEW, new Carrier(2, null), proxyOver(null),
            new ArrayList<>(Arrays.asList(null, 1)), new HashSet<>(Arrays.asList(null, 1)),
            new LinkedHashSet<>(Arrays.asList(null, 1)), new TreeSet<>(List.of(1, 2)), new ArrayDeque<>(List.of(1)),
            new HashMap<>(Collections.singletonMap(null, null)), new LinkedHashMap<>(Collections.singletonMap(null, null)),
            new TreeMap<>(Map.of("k", 1)), new ConcurrentHashMap<>(Map.of("k", 1)), new HashMap<>(), new ArrayList<>(),
            new HashSet<>(Arrays.asList(new HashSet<>(Arrays.asList((Object) null)), null)),
            new ArrayList<>(Arrays.asList(new Carrier(3, null), null, new ArrayList<>(Arrays.asList((Object) null)))),
        };
        assertEquals(19, values.length);
        for (Object value : values) {
            try (DerMarshalInputStream in = open(streamOf(new Carrier(1, value)))) {
                Object read = ((Carrier) in.readObject()).value;
                assertEquals(value == null, read == null, String.valueOf(value));
                if (value instanceof Collection<?> || value instanceof Map<?, ?>) {
                    int written = value instanceof Map<?, ?> vm ? vm.size() : ((Collection<?>) value).size();
                    // an empty map is read back as an empty collection (AnyCodec's table)
                    int got = read instanceof Map<?, ?> rm ? rm.size() : ((Collection<?>) read).size();
                    assertEquals(written, got, String.valueOf(value));
                }
            }
        }
    }

    /** {@code [8]}: a top-level proxy's handler record is a region, verified in the encode direction. */
    @Test
    void inTheHandlerOfATopLevelProxy() throws Exception {
        assertRefusedByTheWalk(0xA8, proxyOver(N));
    }

    /** A proxy held in a record: its handler is verified by the region verifier, entered from the record's walk. */
    @Test
    void inTheHandlerOfAProxyHeldInARecord() throws Exception {
        assertRefusedByTheWalk(0xA1, new Idle(1, proxyOver(N)));
    }

    /** {@code [30]} and {@code [31]} never hold NULL: admission refuses both in a field nothing reads, in a record and in a region. */
    @Test
    void aNullInsideACollectionWrapperInAnUnreadField() throws Exception {
        // the Integer each NULL replaces is as long as its wrapper
        byte[] canonical = { (byte) 0xBE, 0x02, 0x05, 0x00 };
        assertCollectionWrapperRefused(new Idle(1, N), SHORT_MARKER, canonical);
        assertCollectionWrapperRefused(proxyOver(N), SHORT_MARKER, canonical);
        Integer longer = 0x5A5A5A;
        byte[] longMarker = { (byte) 0x83, 0x03, 0x5A, 0x5A, 0x5A };
        byte[] ordered = { (byte) 0xBF, 0x1F, 0x02, 0x05, 0x00 };
        assertCollectionWrapperRefused(new Idle(1, longer), longMarker, ordered);
        assertCollectionWrapperRefused(proxyOver(longer), longMarker, ordered);
    }

    private static void assertCollectionWrapperRefused(Object item, byte[] marker, byte[] wrapper) throws Exception {
        byte[] good = streamOf(item);
        open(good).close();
        byte[] bad = withReplaced(good, marker, wrapper);
        AnyFieldStreamAdmissionTest.BUILT.set(0);
        IOException refused = assertThrows(IOException.class, () -> open(bad));
        assertTrue(DerStreamAdmissionCharacterisationTest.chain(refused)
                .contains("StreamSchemaDedup: Any collection inner tag must be SEQUENCE or SET"),
                () -> DerStreamAdmissionCharacterisationTest.chain(refused));
        assertEquals(0, AnyFieldStreamAdmissionTest.BUILT.get(), "admission builds nothing");
    }

    /** {@code [9]}: a top-level array of records has an entry point of its own into the walk. */
    @Test
    void inARecordOfATopLevelArray() throws Exception {
        assertRefusedByTheWalk(0xA9, new Idle[] { new Idle(1, N) });
    }
}
