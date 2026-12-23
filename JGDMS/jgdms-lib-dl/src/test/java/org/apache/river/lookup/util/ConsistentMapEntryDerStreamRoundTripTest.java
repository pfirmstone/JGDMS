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
package org.apache.river.lookup.util;

import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * {@link ConsistentMapEntry}'s key and value are serial fields declared {@code Object}, sent here
 * through a DER object stream. In this package because the class is package-private.
 */
public class ConsistentMapEntryDerStreamRoundTripTest {

    private static ConsistentMapEntry<?, ?> overDer(Object value) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DerMarshalOutputStream out = new DerMarshalOutputStream(bytes)) {
            out.writeObject(value);
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (ConsistentMapEntry<?, ?>) in.readObject();
        }
    }

    @Test
    public void mapEntryKeepsItsKeyAndValue() throws Exception {
        Uuid id = UuidFactory.generate();

        ConsistentMapEntry<?, ?> decoded = overDer(new ConsistentMapEntry<>("key", id));

        assertEquals("key", decoded.getKey());
        assertEquals(id, decoded.getValue());

        ConsistentMapEntry<?, ?> empty = overDer(new ConsistentMapEntry<>(null, null));
        assertNull(empty.getKey());
        assertNull(empty.getValue());
    }
}
