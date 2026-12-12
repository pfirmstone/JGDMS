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

package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.DerException;
import au.net.zeus.jgdms.der.DerReader;
import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.DerFieldStore;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.fixtures.BrokenSerialForm;
import au.net.zeus.jgdms.der.object.fixtures.ForeignSerializer;
import au.net.zeus.jgdms.der.object.fixtures.Greeter;
import au.net.zeus.jgdms.der.object.fixtures.LeafOverPlainBase;
import au.net.zeus.jgdms.der.object.fixtures.OuterWithNested;
import au.net.zeus.jgdms.der.object.fixtures.OuterWithProxy;
import au.net.zeus.jgdms.der.object.fixtures.PlainBase;
import au.net.zeus.jgdms.der.object.fixtures.ProbeValue;
import au.net.zeus.jgdms.der.object.fixtures.RecordingHandler;
import au.net.zeus.jgdms.der.object.fixtures.UndeclaredReader;
import au.net.zeus.jgdms.der.schema.AtomicSerialFieldDef;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the receiver refuses, or declines to read, before any constructor runs: a proxy its
 * slot cannot hold, a record for a superclass that is not {@code @AtomicSerial}, a chain that
 * names one class twice, and a class whose {@code serialForm()} cannot be read. Also that the
 * bytes handed out for an undeclared name are a copy.
 */
class ReceiverContractBeforeConstructionTest {

    private static final String NESTED = "@AtomicSerial";

    @BeforeEach
    void resetProbes() {
        ForeignSerializer.DECODE_CONSTRUCTED.set(false);
        RecordingHandler.DECODE_CONSTRUCTED.set(false);
    }

    private static byte[] seq(byte[]... tlvs) {
        return DerWriter.writeSequence(List.of(tlvs));
    }

    private static byte[] foreignTlv() throws Exception {
        byte[] tlv = ObjectCodec.encodeNested(new ForeignSerializer(new ProbeValue()), "e", 0);
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "encode-side ctor must not trip the decode probe");
        return tlv;
    }

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    // ---- a proxy is bounded by its slot's declared type ------------------------------------

    private static byte[] outerWithRecordingProxy() throws Exception {
        Greeter proxy = (Greeter) Proxy.newProxyInstance(Greeter.class.getClassLoader(),
                new Class<?>[] { Greeter.class }, new RecordingHandler());
        byte[] wire = ObjectCodec.encodeHierarchy(new OuterWithProxy("t", proxy),
                SchemaGenerator.generateChain(OuterWithProxy.class));
        assertFalse(RecordingHandler.DECODE_CONSTRUCTED.get(),
                "encode must not trip the decode probe");
        return wire;
    }

    /** Control: the proxy decodes into the interface slot it was written from. */
    @Test
    void controlProxyDecodesIntoItsInterfaceSlot() throws Exception {
        OuterWithProxy back = ObjectCodec.decodeHierarchy(OuterWithProxy.class,
                SchemaGenerator.generateChain(OuterWithProxy.class), outerWithRecordingProxy());
        assertNotNull(back.getGreeter());
        assertTrue(Proxy.isProxyClass(back.getGreeter().getClass()));
        assertTrue(RecordingHandler.DECODE_CONSTRUCTED.get(),
                "control: decoding the proxy builds its handler, so the probe can see it");
    }

    /**
     * The same bytes, sent for a class whose slot is declared as a concrete class
     * ({@code OuterWithNested.inner} is a {@code NestedValue}). No proxy can be a
     * {@code NestedValue}, so the proxy is refused before its handler is decoded.
     */
    @Test
    void proxyInAConcreteSlotIsRefusedBeforeItsHandlerIsBuilt() throws Exception {
        AtomicSerialSchemaRecord honest =
                SchemaGenerator.generateChain(OuterWithProxy.class).chain().get(0);
        List<AtomicSerialFieldDef> fields = new ArrayList<>();
        for (AtomicSerialFieldDef def : honest.fields()) {
            fields.add(def.wireName().equals("greeter")
                    ? new AtomicSerialFieldDef("inner", def.wireType()) : def);
        }
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(OuterWithNested.class.getName(), fields)));
        byte[] wire = outerWithRecordingProxy();

        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(OuterWithNested.class, chain, wire));
        assertFalse(RecordingHandler.DECODE_CONSTRUCTED.get(),
                "the proxy's handler was built before the decode failed; threw " + describe(t));
        assertTrue(describe(t).contains("refused before a proxy class is defined"),
                "the failure must be the slot refusing the proxy; threw " + describe(t));
    }

    // ---- only @AtomicSerial classes are callers --------------------------------------------

    /**
     * The peer sends a record for {@code PlainBase}, a superclass of the receiver class that
     * is not {@code @AtomicSerial}. Its constructor is never a GetArg caller, so the record
     * gets no store: its SEQUENCE is consumed and nothing in it is decoded.
     */
    @Test
    void recordForANonAnnotatedSuperclassGetsNoStore() throws Exception {
        List<AtomicSerialSchemaRecord> rootFirst = List.of(
                new AtomicSerialSchemaRecord(PlainBase.class.getName(),
                        List.of(new AtomicSerialFieldDef("extra", NESTED))),
                new AtomicSerialSchemaRecord(LeafOverPlainBase.class.getName(), List.of()));
        byte[] wire = seq(seq(foreignTlv()), seq());

        Map<Class<?>, DerFieldStore> stores = ObjectCodec.buildStores(rootFirst,
                new DerReader(wire).readSequence(), LeafOverPlainBase.class,
                ResolutionContext.NONE, null);
        assertEquals(Set.of(LeafOverPlainBase.class), stores.keySet(),
                "only the @AtomicSerial class is a caller");
        assertFalse(ForeignSerializer.DECODE_CONSTRUCTED.get(),
                "nothing sent under the non-annotated superclass is decoded");
    }

    @Test
    void chainNamingOneClassTwiceIsRefused() {
        AtomicSerialSchemaRecord r =
                new AtomicSerialSchemaRecord(UndeclaredReader.class.getName(), List.of());
        DerException e = assertThrows(DerException.class, () -> ObjectCodec.buildStores(
                List.of(r, r), new DerReader(seq(seq(), seq())).readSequence(),
                UndeclaredReader.class, ResolutionContext.NONE, null));
        assertTrue(e.getMessage().contains("two records"), e.getMessage());
    }

    // ---- a serialForm() that cannot be read is refused -------------------------------------

    /**
     * A class that declares a {@code serialForm()} which throws is not a class with no
     * parameters. Treating it as one would build the object from defaults.
     */
    @Test
    void unreadableSerialFormIsRefusedNotDefaulted() {
        assertThrows(DerException.class, () -> SchemaGenerator.parameters(BrokenSerialForm.class));
        assertThrows(DerException.class, () -> SchemaGenerator.parameters(BrokenSerialForm.class),
                "the refusal is the same on every call, not only the first");

        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(BrokenSerialForm.class.getName(), List.of())));
        Throwable t = assertThrows(Throwable.class,
                () -> ObjectCodec.decodeHierarchy(BrokenSerialForm.class, chain, seq(seq())));
        assertFalse(BrokenSerialForm.decodeConstructed,
                "the class was built from defaults; threw " + describe(t));
        assertTrue(describe(t).contains("serialForm()"),
                "the failure must name the unreadable serial form; threw " + describe(t));
    }

    // ---- undeclared bytes are a copy --------------------------------------------------------

    @Test
    void undeclaredBytesAreACopy() throws Exception {
        byte[] sent = foreignTlv();
        AtomicSerialSchemaRecord peer = new AtomicSerialSchemaRecord(
                UndeclaredReader.class.getName(),
                List.of(new AtomicSerialFieldDef("extra", NESTED)));
        DerFieldStore store = new DerFieldStore(peer, new DerReader(seq(seq(sent))).readSequence(),
                ResolutionContext.NONE, name -> false);

        byte[] first = store.rawUndeclared("extra");
        assertArrayEquals(sent, first);
        first[0] ^= (byte) 0xFF;
        byte[] second = store.rawUndeclared("extra");
        assertNotSame(first, second);
        assertArrayEquals(sent, second, "a caller's change to the returned array must not reach the store");
    }
}
