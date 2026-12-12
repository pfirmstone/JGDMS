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
import java.util.Set;
import javax.security.auth.x500.X500Principal;
import org.apache.river.api.io.AtomicSerial;

/**
 * An {@code @AtomicSerial} class whose serial form declares a collection parameter with no
 * type arguments. The schema generator must refuse it. The Java field of the same name
 * carries a full generic type, which the generator must not read.
 */
@AtomicSerial
public final class NoTypeArguments {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("items", Set.class),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, NoTypeArguments o) throws IOException {
        arg.put("items", o.items);
        arg.writeArgs();
    }

    private final Set<X500Principal> items = Set.of();

    public NoTypeArguments() { }

    public NoTypeArguments(AtomicSerial.GetArg arg) throws IOException {
    }
}
