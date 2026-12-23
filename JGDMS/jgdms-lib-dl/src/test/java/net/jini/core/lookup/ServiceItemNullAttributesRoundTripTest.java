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
package net.jini.core.lookup;

import java.util.Collections;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.entry.Entry;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** The constructor allows null attribute sets, so both codecs have to carry them. */
public class ServiceItemNullAttributesRoundTripTest {

    @Test
    public void nullAttributeSetsRoundTrip() throws Exception {
        ServiceItem item = new ServiceItem(new ServiceID(1L, 2L), "the service", null);
        ServiceItem[] copies = {
            (ServiceItem) new MarshalledInstance(item, Collections.emptyList(),
                    new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null)).get(false),
            (ServiceItem) new AtomicMarshalledInstance(item).get(false)
        };
        for (ServiceItem got : copies) {
            assertEquals(item.serviceID, got.serviceID);
            assertEquals("the service", got.service);
            assertNull(got.attributeSets);
        }
    }

    @Test
    public void presentAttributeSetsStayArrays() throws Exception {
        ServiceItem item = new ServiceItem(null, "the service", new Entry[0]);
        assertEquals(0, ((ServiceItem) new AtomicMarshalledInstance(item).get(false)).attributeSets.length);
        assertEquals(0, ((ServiceItem) new MarshalledInstance(item, Collections.emptyList(),
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null)).get(false)).attributeSets.length);
    }
}
