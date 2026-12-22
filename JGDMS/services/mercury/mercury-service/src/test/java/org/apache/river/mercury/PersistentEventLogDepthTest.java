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
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.jini.core.event.RemoteEvent;
import net.jini.id.UuidFactory;
import net.jini.io.MarshalledInstance;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertEquals;

/**
 * An event whose sources are nested too deeply to be read back is refused when it is added, so the
 * events stored after it are not lost.
 *
 * <p>Before 2026-12-23 the DER encoder wrote such an event; the failed read then deleted the log file
 * holding it, and every later event in that file with it. The log still deletes a file it cannot
 * read, and the depth check does not stop every unreadable event from being written. Two routes are
 * known (delta review finding 1, 2026-12-23): a set or map whose elements or keys differ on the wire
 * and become equal on receipt, and the retained bytes of a proxy that lost an interface, which are
 * written again with no depth check. An event of either kind is still stored, and still takes the
 * later events of its file with it.
 */
public class PersistentEventLogDepthTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** The most events that can be nested as one another's source, under the DER nesting limit. */
    private static final int DEEPEST = 8;

    private static RemoteEvent event(Object source, long seqNum) {
        return new RemoteEvent(source, 1L, seqNum, (MarshalledInstance) null);
    }

    /** An event whose source is an event, {@code depth} times over. */
    private static RemoteEvent nested(int depth, long seqNum) {
        Object source = "innermost";
        for (int i = 0; i < depth; i++) {
            source = event(source, i);
        }
        return event(source, seqNum);
    }

    /**
     * Adds five events, the second nested {@code depth} deep, then delivers what the log holds.
     * {@code refused} collects the sequence numbers {@code add} rejected.
     */
    private List<Long> deliver(int depth, List<Long> refused) throws Exception {
        File dir = tmp.newFolder();
        PersistentEventLog log = new PersistentEventLog(UuidFactory.generate(), dir);
        log.init();
        for (long seqNum = 1; seqNum <= 5; seqNum++) {
            try {
                log.add(seqNum == 2 ? nested(depth, seqNum) : event("plain", seqNum));
            } catch (IOException e) {
                refused.add(seqNum);
            }
        }
        List<Long> delivered = new ArrayList<>();
        // Bounded: a read that fails moves the log on rather than returning an event.
        for (int attempt = 0; attempt < 12 && !log.isEmpty(); attempt++) {
            try {
                delivered.add(log.next().getSequenceNumber());
                log.remove();
            } catch (IOException e) {
                // the log has moved to its next file
            }
        }
        log.close();
        return delivered;
    }

    @Test
    public void theDeepestReadableEventIsStoredAndDelivered() throws Exception {
        List<Long> refused = new ArrayList<>();
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L), deliver(DEEPEST, refused));
        assertEquals(List.of(), refused);
    }

    @Test
    public void anEventTooDeepToReadIsRefusedAndTheLaterOnesSurvive() throws Exception {
        List<Long> refused = new ArrayList<>();
        assertEquals(List.of(1L, 3L, 4L, 5L), deliver(DEEPEST + 1, refused));
        assertEquals(List.of(2L), refused);
    }
}
