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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.event.RemoteEvent;
import net.jini.io.MarshalledInstance;
import org.apache.river.api.io.AtomicMarshalledInstance;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Tests for the {@link EventWriter#write} DER write site (commit 221fe251c,
 * JGDMS task #23 coverage).
 *
 * <p>Until the {@code Object.class} serial field rule of
 * {@code docs/SOW-RemoteEvent-Source-DER-Encoding.md} (eae74ce08) was restored
 * on 2026-12-23, after its accidental revert in 474a323d2, this class pinned
 * the resulting failure: no {@code RemoteEvent} could be written. The pinned
 * test is now the round trip it asked to be replaced with.
 *
 * <p>Both tests require {@code jgdms-der} on the test runtime classpath. The
 * dual-read test additionally requires a SecurityManager-capable JDK (e.g.
 * DirtyChai) to run: {@link AtomicMarshalledInstance}'s JOSS input stream
 * performs a {@code SerializablePermission} subclass check via
 * {@code AccessController.doPrivileged}/{@code Permission.checkGuard}, which
 * throws {@code SecurityException: checking permissions is not supported} on a
 * vanilla (SecurityManager-removed, JEP 486) JDK 24+. Run with a DirtyChai
 * {@code JAVA_HOME} and {@code -Djava.security.manager=allow}.
 */
public class EventWriterDerFormatTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void eventWithAtomicSerialSourceRoundTripsThroughTheDerLog() throws Exception {
        DerFixtures.Payload source = new DerFixtures.Payload("event-source");
        MarshalledInstance handback = new MarshalledInstance(new DerFixtures.Payload("handback"));
        RemoteEvent event = new RemoteEvent(source, 1L, 100L, handback);

        File logFile = tmp.newFile("mercury-event-writer-der.log");
        StreamKey key = new StreamKey(logFile, StreamType.OUTPUT);

        EventWriter writer = new EventWriter();
        try (LogOutputStream out = new LogOutputStream(logFile, key, false)) {
            writer.write(event, out);
        }

        // The stored record must be DER. EventReader also reads the older JOSS form, so reading
        // the event back says nothing about what was written.
        try (ObjectInputStream stored = new ObjectInputStream(new FileInputStream(logFile)) {
                @Override
                protected void readStreamHeader() {
                    // EventWriter writes no stream header
                }
            }) {
            assertEquals(MarshallingFormat.ATOMIC_DER.getFormat(),
                    ((MarshalledInstance) stored.readObject()).getPayloadFormat());
        }

        EventReader reader = new EventReader();
        RemoteEvent decoded;
        try (FileInputStream in = new FileInputStream(logFile)) {
            decoded = reader.read(in);
        }

        assertEquals(source, decoded.getSource());
        assertEquals(1L, decoded.getID());
        assertEquals(100L, decoded.getSequenceNumber());
        assertEquals(new DerFixtures.Payload("handback"), decoded.getRegistrationInstance().get(false));
    }

    // ── dual-read: EventReader still decodes pre-migration JOSS data ────────

    @Test
    public void legacyJossEncodedEventStillDecodesViaEventReader() throws Exception {
        DerFixtures.Payload source = new DerFixtures.Payload("legacy-event-source");
        MarshalledInstance handback = new MarshalledInstance(new DerFixtures.Payload("legacy-handback"));
        RemoteEvent original = new RemoteEvent(source, 2L, 200L, handback);

        // Exactly the pre-221fe251c EventWriter.write shape: wrap the whole
        // RemoteEvent in the legacy JOSS AtomicMarshalledInstance, not a
        // DER-tagged MarshalledInstance.
        AtomicMarshalledInstance mi = new AtomicMarshalledInstance(original);

        File logFile = tmp.newFile("mercury-event-reader-legacy-joss.log");
        StreamKey key = new StreamKey(logFile, StreamType.OUTPUT);
        try (LogOutputStream out = new LogOutputStream(logFile, key, false)) {
            // Mirror EventWriter's own EventOutputStream shape closely enough
            // to be read back by the real EventReader: a bare ObjectOutputStream
            // writing a single MarshalledInstance, no stream header (EventReader
            // relies on EventOutputStream/EventInputStream suppressing headers so
            // consecutive log records concatenate without object-stream framing
            // overhead; a single-record file works with a plain ObjectOutputStream
            // too since EventReader's EventInputStream reads exactly one object).
            try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(out) {
                @Override
                protected void writeStreamHeader() throws IOException {
                    // no-op, matching EventWriter.EventOutputStream
                }
            }) {
                oos.writeObject(mi);
                oos.flush();
            }
            // Not calling out.sync(): fsync-to-disk durability is orthogonal
            // to what this test proves (the bytes are readable once flushed
            // and the stream is closed), and fsync can fail in sandboxed/
            // container filesystems unrelated to the JOSS/DER logic under
            // test.
        }

        EventReader reader = new EventReader();
        RemoteEvent decoded;
        try (FileInputStream in = new FileInputStream(logFile)) {
            decoded = reader.read(in);
        }

        assertNotNull("EventReader must still decode a legacy JOSS-encoded RemoteEvent",
                decoded);
        assertEquals(source, decoded.getSource());
        assertEquals(2L, decoded.getID());
        assertEquals(200L, decoded.getSequenceNumber());
    }
}
