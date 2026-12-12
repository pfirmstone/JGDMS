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
import java.util.Set;
import javax.security.auth.x500.X500Principal;
import org.apache.river.api.io.AtomicSerial;

/** One parameter declared as {@code List<Set<X500Principal>>}: element types two levels deep. */
@AtomicSerial
public final class NestedSetHolder {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[] {
            new AtomicSerial.SerialForm("groups", List.class,
                    AtomicSerial.SerialForm.typeOf(Set.class, X500Principal.class)),
        };
    }

    public static void serialize(AtomicSerial.PutArg arg, NestedSetHolder o) throws IOException {
        arg.put("groups", o.groups);
        arg.writeArgs();
    }

    private final List<Set<X500Principal>> groups;

    public NestedSetHolder(List<Set<X500Principal>> groups) {
        this.groups = groups;
    }

    @SuppressWarnings("unchecked")
    public NestedSetHolder(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
        this.groups = (List<Set<X500Principal>>) arg.get("groups", null);
    }

    public List<Set<X500Principal>> groups() {
        return groups;
    }
}
