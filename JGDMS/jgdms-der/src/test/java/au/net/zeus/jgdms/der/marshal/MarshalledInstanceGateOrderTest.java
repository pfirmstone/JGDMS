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

package au.net.zeus.jgdms.der.marshal;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import au.net.zeus.jgdms.der.object.fixtures.InitProbe;
import au.net.zeus.jgdms.der.object.fixtures.InitRecorderTop;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The top-level decode path asks the permission gate about the receiver class BEFORE it
 * reads that class's local schema.
 *
 * <p>Reading the local schema invokes the static {@code serialForm()}, which runs the class's
 * static initialiser. A class the gate refuses must not be initialised, so the gate has to
 * come first on both branches of {@code decodeMarshalledInstance}: the one handed an already
 * verified chain and the one that parses the record's own chain.
 *
 * <p>The gate is passed in through the package seam. That the public method passes
 * {@code ObjectCodec::checkPermittedBeforeLocalSchema}, and that this refuses under an
 * installed {@code SecurityManager}, is NOT covered here: a shared unit-test JVM cannot
 * install one. The record is built by hand, from the class NAME, so that building it does
 * not initialise the class either.
 */
class MarshalledInstanceGateOrderTest {

    private static final Consumer<Class<?>> REFUSE = c -> {
        throw new SecurityException("test: refused before the local schema is read");
    };

    @Test
    void refusedTopLevelClassIsNotInitialised() throws Exception {
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(InitRecorderTop.class.getName(), List.of())));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));
        MarshalledInstanceRecord rec = MarshalledInstanceRecord.fromChain(chain, payload);

        assertFalse(InitProbe.initRecorderTopInitialised,
                "precondition: nothing has initialised InitRecorderTop yet");

        // Branch 1: the record's own chain is parsed here.
        assertThrows(SecurityException.class, () -> MarshalledInstanceCodec.decodeMarshalledInstance(
                rec, InitRecorderTop.class, null, null, ResolutionContext.NONE, REFUSE));
        assertFalse(InitProbe.initRecorderTopInitialised,
                "a refused class must not be initialised (chain parsed from the record)");

        // Branch 2: the caller hands in the chain it has already verified.
        assertThrows(SecurityException.class, () -> MarshalledInstanceCodec.decodeMarshalledInstance(
                rec, InitRecorderTop.class, chain, null, ResolutionContext.NONE, REFUSE));
        assertFalse(InitProbe.initRecorderTopInitialised,
                "a refused class must not be initialised (chain handed in verified)");

        // Control: the same record, permitted, decodes; the gate was asked about this class,
        // and the class is now initialised, so the assertions above could have seen it.
        List<Class<?>> asked = new ArrayList<>();
        MarshalledInstanceCodec.Result<InitRecorderTop> result =
                MarshalledInstanceCodec.decodeMarshalledInstance(
                        rec, InitRecorderTop.class, null, null, ResolutionContext.NONE, asked::add);
        assertEquals(List.of(InitRecorderTop.class), asked, "the gate is asked once, about the receiver class");
        assertSame(InitRecorderTop.class, result.object().getClass());
        assertTrue(InitProbe.initRecorderTopInitialised,
                "control: once permitted, the decode initialises the class");
    }
}
