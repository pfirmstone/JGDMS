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
import java.util.List;
import javax.security.auth.x500.X500Principal;
import org.apache.river.api.io.AtomicSerial;

/**
 * An {@code @AtomicSerial} class whose serial-form PARAMETERS differ from its Java fields.
 * The serial form is the contract; the fields are free to change independently of it.
 * <ul>
 *   <li>parameter {@code who} is an {@code X500Principal}; the Java field named {@code who}
 *       is a {@code List<String>} (same name, unrelated type);</li>
 *   <li>parameter {@code other} is an {@code X500Principal}; there is no Java field named
 *       {@code other} at all.</li>
 * </ul>
 * The decoder must bound both parameters by {@code X500Principal}, from the serial form.
 */
@AtomicSerial
public final class ParameterContractHolder {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("who", X500Principal.class),
            new AtomicSerial.SerialForm("other", X500Principal.class),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, ParameterContractHolder o)
            throws IOException {
        arg.put("who", new X500Principal(o.who.get(0)));
        arg.put("other", new X500Principal(o.second));
        arg.writeArgs();
    }

    private final List<String> who;
    private final String second;

    public ParameterContractHolder(String who, String other) {
        this.who = List.of(who);
        this.second = other;
    }

    public ParameterContractHolder(AtomicSerial.GetArg arg)
            throws IOException, ClassNotFoundException {
        this.who = List.of(arg.get("who", null, X500Principal.class).getName());
        this.second = arg.get("other", null, X500Principal.class).getName();
    }

    public String who() {
        return who.get(0);
    }

    public String other() {
        return second;
    }
}
