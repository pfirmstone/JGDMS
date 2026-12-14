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
package au.net.zeus.jgdms.der.marshal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.DerWriter;
import au.net.zeus.jgdms.der.schema.AtomicSerialSchemaRecord;
import au.net.zeus.jgdms.der.schema.SchemaChain;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.junit.jupiter.api.Test;

/**
 * The class a {@code MarshalledInstance} record names as its root is loaded by name
 * ({@code DerMarshalInstanceInput}, {@code resolution.loadClass(leafRecord.className())}) and
 * bounded by the requested type. A root the requested type refuses must not have had its static
 * initialiser run by being named.
 *
 * <p>The record is built from the probe's NAME (an empty-field chain and an empty payload), as
 * {@code MarshalledInstanceGateOrderTest} does, so building it initialises nothing. The probe has
 * its own flag and is used by one test, since a class initialises once per JVM.
 */
class RefusedMarshalRootClassIsNotInitialisedTest {

    /** Written by the probe's static initialiser. Kept outside it so reading it loads no probe. */
    static final class InitLog {
        static final AtomicBoolean ROOT = new AtomicBoolean(false);

        private InitLog() {
        }
    }

    public interface Unrelated {
    }

    /** An {@code @AtomicSerial} class with no fields and a static initialiser. */
    @AtomicSerial
    public static final class ProbRoot {
        static {
            InitLog.ROOT.set(true);
        }

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[0];
        }

        public static void serialize(AtomicSerial.PutArg arg, ProbRoot o) throws IOException {
            arg.writeArgs();
        }

        public ProbRoot(AtomicSerial.GetArg arg) throws IOException {
        }
    }

    private static DerMarshalInstanceInput inputFor(MarshalledInstanceRecord rec) throws IOException {
        return new DerMarshalInstanceInput(new ByteArrayInputStream(rec.payloadBytes()),
                rec.schemaBytes(), Collections.emptyList(), null, false, null);
    }

    @Test
    void aMarshalledInstanceRootRefusedForTheRequestedTypeIsNotInitialised() throws Exception {
        assertFalse(InitLog.ROOT.get(), "precondition: the probe is not initialised");
        SchemaChain.Result chain = SchemaChain.linkAndGetLeafDigest(List.of(
                new AtomicSerialSchemaRecord(ProbRoot.class.getName(), List.of())));
        byte[] payload = DerWriter.writeSequence(List.of(DerWriter.writeSequence(List.of())));
        MarshalledInstanceRecord rec = MarshalledInstanceRecord.fromChain(chain, payload);

        IOException e = assertThrows(IOException.class, () -> inputFor(rec).readObject(Unrelated.class));
        assertTrue(e.getMessage().contains("a MarshalledInstance root names class "
                + ProbRoot.class.getName() + ", which is not admissible where the reader expects "
                + Unrelated.class.getName()), e.getMessage());
        assertFalse(InitLog.ROOT.get(),
                "a root refused for the requested type must not have its static initialiser run");

        // Control, same record: admitted for a request that bounds nothing, so the probe does
        // record an initialisation and the hand-built record is a valid one.
        Object back = inputFor(rec).readObject(Object.class);
        assertTrue(back instanceof ProbRoot, "control: the record decodes as the probe");
        assertTrue(InitLog.ROOT.get(), "control: an admitted class is initialised");
    }
}
