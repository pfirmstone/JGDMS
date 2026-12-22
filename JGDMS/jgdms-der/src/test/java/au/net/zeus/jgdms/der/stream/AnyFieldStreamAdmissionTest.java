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
import net.jini.core.entry.Entry;
import net.jini.core.lookup.ServiceID;
import net.jini.core.lookup.ServiceItem;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A serial field declared {@code Object} travels as {@code any}, and a DER object stream is where
 * a remote call carries it. A {@code MarshalledInstance} of one record is decoded at record level
 * and passes through none of this.
 *
 * <p>Delivery keeps an {@code any} field as raw bytes until the receiving class asks for it. The
 * stream's schema-dedup walk reads the shape of every {@code any} value on the way, so a tag
 * outside the registry is refused whether or not the field is read; the value inside a scalar arm
 * is checked by whole-stream admission, and by nothing else when the class never reads the field.
 */
class AnyFieldStreamAdmissionTest {

    static final AtomicInteger BUILT = new AtomicInteger();

    /** Reads its {@code Object} field. */
    @AtomicSerial
    public static final class Carrier {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("n", int.class), new AtomicSerial.SerialForm("value", Object.class),
            };
        }

        public static void serialize(AtomicSerial.PutArg arg, Carrier c) throws IOException {
            arg.put("n", c.n);
            arg.put("value", c.value);
            arg.writeArgs();
        }

        final int n;
        final Object value;

        Carrier(int n, Object value) {
            this.n = n;
            this.value = value;
        }

        public Carrier(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            BUILT.incrementAndGet();
            n = arg.get("n", 0);
            value = arg.get("value", null);
        }

        /* A decoded list is the codec's own List type: compare lists by their elements. */
        private static Object comparable(Object v) {
            return v instanceof List<?> l ? new java.util.ArrayList<>(l) : v;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Carrier c && c.n == n && Objects.equals(comparable(c.value), comparable(value));
        }

        @Override
        public int hashCode() {
            return n;
        }
    }

    /** Declares an {@code Object} field and never reads it. */
    @AtomicSerial
    public static final class Idle {
        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {
                new AtomicSerial.SerialForm("n", int.class), new AtomicSerial.SerialForm("spare", Object.class),
            };
        }

        public static void serialize(AtomicSerial.PutArg arg, Idle o) throws IOException {
            arg.put("n", o.n);
            arg.put("spare", o.spare);
            arg.writeArgs();
        }

        final int n;
        final Object spare;

        Idle(int n, Object spare) {
            this.n = n;
            this.spare = spare;
        }

        public Idle(AtomicSerial.GetArg arg) throws IOException {
            BUILT.incrementAndGet();
            n = arg.get("n", 0);
            spare = null;
        }
    }

    /** The {@code any} encoding of the Integer 0x5A5A5A: tag {@code [3]}, three content octets. */
    private static final byte[] MARKER = { (byte) 0x83, 0x03, 0x5A, 0x5A, 0x5A };
    private static final Integer MARKER_VALUE = 0x5A5A5A;
    /** The same length under the reserved tag {@code [15]}. */
    private static final byte[] RESERVED_TAG = { (byte) 0x8F, 0x03, 0x5A, 0x5A, 0x5A };
    /** The same length with a leading zero octet: an INTEGER that is not minimal. */
    private static final byte[] NOT_MINIMAL = { (byte) 0x83, 0x03, 0x00, 0x5A, 0x5A };
    /** The {@code any} encoding of the Integer 0x5A5A: tag {@code [3]}, two content octets. */
    private static final byte[] SHORT_MARKER = { (byte) 0x83, 0x02, 0x5A, 0x5A };
    /** {@code [20] EXPLICIT { NULL }}, the same length as {@link #SHORT_MARKER}. */
    private static final byte[] WRAPPED_NULL = { (byte) 0xB4, 0x02, 0x05, 0x00 };

    @BeforeEach
    void reset() {
        BUILT.set(0);
    }

    private static byte[] streamOf(Object... items) throws IOException {
        DerObjectStreamCodec c = new DerObjectStreamCodec();
        for (Object o : items) {
            c.writeObject(o);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        c.drainTo(bos);
        return bos.toByteArray();
    }

    /** Opens through a public constructor: full admission runs before it returns. */
    private static DerMarshalInputStream open(byte[] stream) throws IOException {
        ClassLoader cl = AnyFieldStreamAdmissionTest.class.getClassLoader();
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

    /** A copy of {@code stream} whose single {@code marker} is overwritten by {@code replacement}. */
    private static byte[] withMarkerReplaced(byte[] stream, byte[] marker, byte[] replacement) {
        assertEquals(marker.length, replacement.length, "the replacement keeps every length");
        int at = -1;
        for (int i = 0; i + marker.length <= stream.length; i++) {
            if (java.util.Arrays.equals(stream, i, i + marker.length, marker, 0, marker.length)) {
                assertEquals(-1, at, "the marker occurs once");
                at = i;
            }
        }
        assertTrue(at >= 0, "the marker is in the stream");
        byte[] bad = stream.clone();
        System.arraycopy(replacement, 0, bad, at, replacement.length);
        return bad;
    }

    @Test
    void anObjectFieldRoundTripsThroughAnAdmittedStream() throws Exception {
        List<Carrier> sent = List.of(
                new Carrier(1, "text"),
                new Carrier(2, MARKER_VALUE),
                new Carrier(3, new Carrier(4, new Carrier(5, null))),
                new Carrier(6, List.of(new Carrier(7, "in a list"), "beside it")));
        byte[] stream = streamOf(sent.toArray());
        try (DerMarshalInputStream in = open(stream)) {
            assertEquals(0, BUILT.get(), "admission builds nothing");
            for (Carrier c : sent) {
                assertEquals(c, in.readObject());
            }
        }
    }

    /** The platform's own {@code Object}-typed serial fields, other than the two event sources. */
    @Test
    void serviceItemKeepsItsServiceThroughAnAdmittedStream() throws Exception {
        ServiceItem sent = new ServiceItem(new ServiceID(1L, 2L), new Carrier(1, "the service"), new Entry[0]);
        try (DerMarshalInputStream in = open(streamOf(sent))) {
            ServiceItem got = (ServiceItem) in.readObject();
            assertEquals(sent.serviceID, got.serviceID);
            assertEquals(sent.service, got.service);
        }
    }

    /** {@code count} carriers, each held in the {@code Object} field of the one outside it. */
    private static Carrier chain(int count) {
        Carrier c = new Carrier(0, "leaf");
        for (int i = 1; i < count; i++) {
            c = new Carrier(i, c);
        }
        return c;
    }

    /** The deepest chain the encoder writes is one the stream admits and delivers; one more is not written. */
    @Test
    void theDeepestChainTheEncoderWritesPassesAnAdmittedStream() throws Exception {
        Carrier deepest = chain(9);
        try (DerMarshalInputStream in = open(streamOf(deepest))) {
            assertEquals(deepest, in.readObject());
        }
        assertThrows(IOException.class, () -> streamOf(chain(10)));
    }

    @Test
    void aValueInAnAnyFieldNobodyReadsIsCheckedByAdmissionAlone() throws Exception {
        byte[] good = streamOf(new Idle(1, MARKER_VALUE));
        open(good).close();
        byte[] bad = withMarkerReplaced(good, MARKER, NOT_MINIMAL);

        assertNull(deliveryFailure(bad), "delivery never decodes the field: it accepts the encoding");
        assertEquals(1, BUILT.get());

        BUILT.set(0);
        IOException refused = assertThrows(IOException.class, () -> open(bad));
        assertTrue(DerStreamAdmissionCharacterisationTest.chain(refused).contains("Non-canonical INTEGER"),
                () -> DerStreamAdmissionCharacterisationTest.chain(refused));
        assertEquals(0, BUILT.get(), "admission builds nothing");
    }

    @Test
    void aTagOutsideTheRegistryIsRefusedEvenInAFieldNobodyReads() throws Exception {
        byte[] bad = withMarkerReplaced(streamOf(new Idle(1, MARKER_VALUE)), MARKER, RESERVED_TAG);

        Throwable delivery = deliveryFailure(bad);
        assertNotNull(delivery, "the dedup walk reads the shape of every any value");
        assertTrue(DerStreamAdmissionCharacterisationTest.chain(delivery).contains("Any context tag"),
                () -> DerStreamAdmissionCharacterisationTest.chain(delivery));

        BUILT.set(0);
        IOException refused = assertThrows(IOException.class, () -> open(bad));
        assertTrue(DerStreamAdmissionCharacterisationTest.chain(refused).contains("Any context tag"),
                () -> DerStreamAdmissionCharacterisationTest.chain(refused));
        assertEquals(0, BUILT.get(), "admission builds nothing");
    }

    /**
     * Each value puts the replaced element on a different branch of the walk: the field itself, an element of an ordered and of a
     * canonical collection, a map value, a map key, and the {@code Object} field of a nested record.
     */
    @Test
    void aWrappedNullIsRefusedByAdmissionEvenInAFieldNobodyReads() throws Exception {
        Integer n = 0x5A5A;
        for (Object spare : new Object[] { n, List.of(n), Set.of(n), Map.of("k", n), Map.of(n, "v"), new Carrier(2, n) }) {
            byte[] good = streamOf(new Idle(1, spare));
            open(good).close();
            byte[] bad = withMarkerReplaced(good, SHORT_MARKER, WRAPPED_NULL);
            assertNull(deliveryFailure(bad), "delivery never decodes the field: it accepts the form");

            BUILT.set(0);
            IOException refused = assertThrows(IOException.class, () -> open(bad), spare::toString);
            assertTrue(DerStreamAdmissionCharacterisationTest.chain(refused)
                    .contains("StreamSchemaDedup: atomicSerialObject Any tag [20] must not wrap NULL"),
                    () -> DerStreamAdmissionCharacterisationTest.chain(refused));
            assertEquals(0, BUILT.get(), "admission builds nothing");
        }
    }

    @Test
    void aValueInAnAnyFieldThatIsReadIsRefusedByDeliveryToo() throws Exception {
        byte[] good = streamOf(new Carrier(1, MARKER_VALUE));
        open(good).close();
        byte[] bad = withMarkerReplaced(good, MARKER, NOT_MINIMAL);

        assertNotNull(deliveryFailure(bad), "delivery decodes the field and refuses the encoding");

        BUILT.set(0);
        assertThrows(IOException.class, () -> open(bad));
        assertEquals(0, BUILT.get(), "admission builds nothing");
    }
}
