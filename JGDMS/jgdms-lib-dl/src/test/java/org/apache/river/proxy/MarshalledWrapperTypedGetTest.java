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
package org.apache.river.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.Collections;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.io.MarshalledInstance;
import net.jini.lookup.entry.StatusType;
import org.junit.Test;

/**
 * CL-LATTICE-0043: the typed getters of {@link MarshalledWrapper} unmarshal the wrapped DER
 * instance as the type given, and refuse another type; the getters that take no type are
 * refused by DER for a record.
 */
public class MarshalledWrapperTypedGetTest {

    private static MarshalledWrapper wrapperOfDerStatusType() throws IOException {
        MarshalledInstance mi = new MarshalledInstance(StatusType.ERROR, Collections.emptySet(),
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
        assertEquals("the fixture is a DER instance", MarshallingFormat.ATOMIC_DER.getFormat(),
                mi.getPayloadFormat());
        return new MarshalledWrapper(mi);
    }

    @Test
    public void getWithTheTypeReturnsTheTypedObject() throws Exception {
        StatusType back = wrapperOfDerStatusType().get(StatusType.class);
        assertSame(StatusType.ERROR, back);
    }

    @Test
    public void getWithTheTypeAndLoadersReturnsTheTypedObject() throws Exception {
        StatusType back = wrapperOfDerStatusType().get(null, null, Collections.emptyList(), StatusType.class);
        assertSame(StatusType.ERROR, back);
    }

    @Test
    public void getWithAnotherTypeIsRefused() throws Exception {
        MarshalledWrapper w = wrapperOfDerStatusType();
        try {
            Object got = w.get(String.class);
            fail("a StatusType was returned as a String: " + got);
        } catch (IOException expected) {
            // refused; the tests above show the same wrapper reads as its own type
        }
        try {
            Object got = w.get(null, null, Collections.emptyList(), String.class);
            fail("a StatusType was returned as a String: " + got);
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage() != null);
        }
    }
}
