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
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.river.api.io.AtomicSerial;

/**
 * An {@code @AtomicSerial} event source that counts how often it has been reconstructed, so that
 * a test can tell a refusal before construction from one after it.
 */
@AtomicSerial
public class CountedSource {

    /** Number of times the {@code (GetArg)} constructor has run in this JVM. */
    public static final AtomicInteger CONSTRUCTED = new AtomicInteger();

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("name", String.class),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, CountedSource o) throws IOException {
        arg.put("name", o.name);
        arg.writeArgs();
    }

    private final String name;

    public CountedSource(String name) {
        this.name = name;
    }

    public CountedSource(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
        CONSTRUCTED.incrementAndGet();
        name = arg.get("name", null, String.class);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CountedSource && ((CountedSource) o).name.equals(name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }
}
