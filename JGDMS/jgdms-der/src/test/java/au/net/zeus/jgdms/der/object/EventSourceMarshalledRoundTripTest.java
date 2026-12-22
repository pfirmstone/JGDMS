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

import au.net.zeus.jgdms.der.object.fixtures.CountedSource;
import au.net.zeus.jgdms.der.object.fixtures.FixtureLease;
import au.net.zeus.jgdms.der.schema.SchemaGenerator;
import java.util.Collections;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEvent;
import net.jini.io.MarshalledInstance;
import net.jini.core.constraint.MarshallingFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code EventRegistration.source} and {@code RemoteEvent.source} are both declared
 * {@code Object.class}, and both travel as {@code Any}. These round trips go through an
 * {@code ATOMIC_DER} {@link MarshalledInstance}, which is decoded at record level: whole-stream
 * admission does not run on this path. The DER object stream, where it does, is covered by
 * {@code AnyFieldStreamAdmissionTest}.
 */
class EventSourceMarshalledRoundTripTest {

    private static <T> T roundTrip(Object value, Class<T> type) throws Exception {
        MarshalledInstance mi = new MarshalledInstance(value, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
        assertEquals(MarshallingFormat.ATOMIC_DER.getFormat(), mi.getPayloadFormat());
        return mi.get(false, type);
    }

    private static void assertRoundTrips(Object source) throws Exception {
        EventRegistration out = roundTrip(
                new EventRegistration(5L, source, new FixtureLease(1234L), 9L), EventRegistration.class);
        assertEquals(source, out.getSource());
        assertEquals(5L, out.getID());
        assertEquals(9L, out.getSequenceNumber());
        assertEquals(1234L, out.getLease().getExpiration());
    }

    @Test
    void eventRegistrationSourceResolvesToAny() throws Exception {
        assertEquals(SchemaGenerator.ANY, SchemaGenerator.generate(EventRegistration.class).fields()
                .stream().filter(f -> "source".equals(f.wireName())).findFirst().orElseThrow().wireType());
    }

    @Test
    void eventRegistrationWithAtomicSerialSource() throws Exception {
        assertRoundTrips(new CountedSource("lookup-service"));
    }

    @Test
    void eventRegistrationWithScalarSource() throws Exception {
        assertRoundTrips(Integer.valueOf(3));
    }

    @Test
    void remoteEventWithAtomicSerialSource() throws Exception {
        CountedSource source = new CountedSource("lookup-service");
        RemoteEvent out = roundTrip(
                new RemoteEvent(source, 1L, 2L, (MarshalledInstance) null), RemoteEvent.class);
        assertEquals(source, out.getSource());
        assertEquals(1L, out.getID());
        assertEquals(2L, out.getSequenceNumber());
    }
}
