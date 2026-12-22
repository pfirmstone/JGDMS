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
package org.apache.river.mercury;

import au.net.zeus.jgdms.der.stream.DerMarshalInputStream;
import au.net.zeus.jgdms.der.stream.DerMarshalOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import net.jini.core.event.RemoteEvent;
import net.jini.io.MarshalledInstance;
import org.apache.river.mercury.proxy.RemoteEventData;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

/**
 * {@code RemoteEventData.cookie} is a serial field declared {@code Object}; mercury returns it with
 * each event a client pulls from the mailbox. The class lives in mercury-dl and is tested here, where
 * there is a test classpath with the DER codec on it.
 */
public class RemoteEventDataDerRoundTripTest {

    @Test
    public void cookieRoundTripsThroughADerStream() throws Exception {
        DerFixtures.Payload cookie = new DerFixtures.Payload("cookie");
        RemoteEventData sent = new RemoteEventData(
                new RemoteEvent("source", 1L, 2L, (MarshalledInstance) null), cookie);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DerMarshalOutputStream out = new DerMarshalOutputStream(bytes)) {
            out.writeObject(sent);
        }
        try (DerMarshalInputStream in = new DerMarshalInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertEquals(cookie, ((RemoteEventData) in.readObject()).getCookie());
        }
    }
}
