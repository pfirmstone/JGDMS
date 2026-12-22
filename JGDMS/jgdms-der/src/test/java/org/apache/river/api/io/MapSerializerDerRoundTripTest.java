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

package org.apache.river.api.io;

import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code MapSerializer.Ent}'s key and value are serial fields declared {@code Object}. In this
 * package because both classes are package-private.
 */
class MapSerializerDerRoundTripTest {

    @Test
    void entryKeyAndValueRoundTripThroughADerStream() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DerMarshalOutputStream out = new DerMarshalOutputStream(bytes)) {
            out.writeObject(new MapSerializer<>(Map.of("key", 42)));
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            Map<?, ?> got = (Map<?, ?>) in.readObject();
            Map.Entry<?, ?> entry = got.entrySet().iterator().next();
            assertEquals("key", entry.getKey());
            assertEquals(42, entry.getValue());
        }
    }
}
