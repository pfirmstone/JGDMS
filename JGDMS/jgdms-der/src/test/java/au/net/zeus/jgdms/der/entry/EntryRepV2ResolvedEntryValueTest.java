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

package au.net.zeus.jgdms.der.entry;

import au.net.zeus.jgdms.der.entry.EntryRepV2EntryValueTest.Note;
import java.io.IOException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.MarshalDelegate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A space-entry slice with a schema of its own is refused when what it builds
 * is a {@code @SerialEntry} entry that no record carried, so that the refusing
 * scope around the decode saw nothing. A package's {@code MarshalDelegate} can
 * build such a thing; {@link Delegate} is registered for that in this module's
 * test resources. Runtime tier: fast.
 */
public class EntryRepV2ResolvedEntryValueTest {

    /** Encoded as itself; {@link Delegate} builds what {@code builds} names. */
    @AtomicSerial
    public static class StandIn {
        public final String builds;

        public static SerialForm[] serialForm() {
            return new SerialForm[]{new SerialForm("builds", String.class)};
        }

        public static void serialize(PutArg arg, StandIn s) throws IOException {
            arg.put("builds", s.builds);
            arg.writeArgs();
        }

        public StandIn(String builds) {
            this.builds = builds;
        }

        public StandIn(GetArg arg) throws IOException, ClassNotFoundException {
            this(arg.get("builds", null, String.class));
        }
    }

    /** Serves {@link StandIn} only. */
    public static class Delegate implements MarshalDelegate {

        @Override
        public SerialForm[] serialForm(Class<?> c) {
            return StandIn.serialForm();
        }

        @Override
        public void serialize(Class<?> c, PutArg arg, Object o) throws IOException {
            StandIn.serialize(arg, (StandIn) o);
        }

        @Override
        public Object create(Class<?> c, GetArg arg) throws IOException, ClassNotFoundException {
            switch (new StandIn(arg).builds) {
                case "entry":
                    return new Note("n");
                case "entry array":
                    return new Note[0];
                default:
                    return new String[0];
            }
        }

        @Override
        public Class<?>[] servedClasses() {
            return new Class<?>[]{StandIn.class};
        }
    }

    private static Object decode(String builds) throws Exception {
        EntryRepV2Codec.Slice slice = EntryRepV2Codec.encodeFieldSlice(new StandIn(builds));
        Map<String, byte[]> schemaTable = new HashMap<>();
        schemaTable.put(HexFormat.of().formatHex(slice.valueSchemaDigest()), slice.chainBytes());
        return EntryRepV2Codec.decodeFieldValue(slice.sliceBytes(), Object.class, schemaTable);
    }

    @Test
    public void anEntryBuiltFromNoRecordIsRefused() throws Exception {
        assertArrayEquals(new String[0], (String[]) decode("strings"),
                "control: the delegate builds the value");
        for (String builds : new String[]{"entry", "entry array"}) {
            IOException refused = assertThrows(IOException.class, () -> decode(builds), builds);
            assertTrue(refused.getMessage().contains("may not be stored as an entry field"),
                    refused.getMessage());
        }
    }
}
