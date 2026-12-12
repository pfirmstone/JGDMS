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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;

import net.jini.io.MarshalledInstance;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * An {@link AtomicMarshalledInstance} always unmarshals with Java Object Serialization, so
 * one that arrives on a stream requiring no format must not be allowed to carry another
 * format's label: a guard that reads {@code getPayloadFormat()} would take it for that
 * format while {@code get()} reads Java serialization.
 */
@SuppressWarnings("deprecation")
public class AtomicMarshalledInstanceLabelTest {

    private static final String DER_LABEL = "JGDMS-STD-006/ATOMIC-DER";

    private static void setLabel(AtomicMarshalledInstance ami, String label) throws Exception {
        Field f = MarshalledInstance.class.getDeclaredField("payloadFormat");
        f.setAccessible(true);
        f.set(ami, label);
    }

    private static byte[] write(Object o) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new AtomicMarshalOutputStream(baos, null);
        oos.writeObject(o);
        oos.flush();
        return baos.toByteArray();
    }

    private static Object read(byte[] bytes) throws Exception {
        ObjectInputStream in = AtomicMarshalInputStream.create(
                new ByteArrayInputStream(bytes), null, false, null, null, false);
        return in.readObject();
    }

    private static boolean chainHas(Throwable t, String text) {
        for (; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void aDerLabelOnAnAtomicMarshalledInstanceIsRefusedOnRead() throws Exception {
        AtomicMarshalledInstance liar = new AtomicMarshalledInstance("value");
        assertEquals("JOSS", liar.getPayloadFormat());
        setLabel(liar, DER_LABEL);
        assertEquals(DER_LABEL, liar.getPayloadFormat());
        byte[] bytes = write(liar);
        try {
            Object back = read(bytes);
            fail("a Java-serialization instance labelled DER was admitted: " + back);
        } catch (Exception e) {
            assertTrue("expected the label refusal in " + e,
                    chainHas(e, "but its payloadFormat is"));
        }
    }

    @Test
    public void controlAnHonestlyLabelledInstanceRoundTrips() throws Exception {
        AtomicMarshalledInstance ami = new AtomicMarshalledInstance("value");
        Object back = read(write(ami));
        assertTrue(back instanceof AtomicMarshalledInstance);
        AtomicMarshalledInstance r = (AtomicMarshalledInstance) back;
        assertEquals("JOSS", r.getPayloadFormat());
        assertFalse(r.isNull());
        assertEquals("value", r.get(false, String.class));
    }

    @Test
    public void controlAnInstanceOfNullRoundTrips() throws Exception {
        AtomicMarshalledInstance ami = new AtomicMarshalledInstance((Object) null);
        assertTrue(ami.isNull());
        Object back = read(write(ami));
        assertTrue(back instanceof AtomicMarshalledInstance);
        assertTrue(((AtomicMarshalledInstance) back).isNull());
    }
}
