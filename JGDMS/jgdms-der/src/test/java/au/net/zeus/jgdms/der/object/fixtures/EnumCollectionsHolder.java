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

package au.net.zeus.jgdms.der.object.fixtures;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import org.apache.river.api.io.AtomicSerial;

/** Enum elements and enum map values: their class is the declared type argument. */
@AtomicSerial
public final class EnumCollectionsHolder {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("states", Set.class, Status.class),
            new AtomicSerial.SerialForm("byName", Map.class, String.class, Status.class),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, EnumCollectionsHolder o) throws IOException {
        arg.put("states", o.states);
        arg.put("byName", o.byName);
        arg.writeArgs();
    }

    private final Set<Status> states;
    private final Map<String, Status> byName;

    public EnumCollectionsHolder(Set<Status> states, Map<String, Status> byName) {
        this.states = states;
        this.byName = byName;
    }

    @SuppressWarnings("unchecked")
    public EnumCollectionsHolder(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
        this.states = (Set<Status>) arg.get("states", null);
        this.byName = (Map<String, Status>) arg.get("byName", null);
    }

    public Set<Status> states() {
        return states;
    }

    public Map<String, Status> byName() {
        return byName;
    }
}
