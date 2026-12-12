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
import org.apache.river.api.io.AtomicSerial;

/** An {@code @AtomicSerial} class whose superclass, {@link PlainBase}, is not annotated. */
@AtomicSerial
public final class LeafOverPlainBase extends PlainBase {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[0];
    }

    public static void serialize(AtomicSerial.PutArg arg, LeafOverPlainBase o) throws IOException {
        arg.writeArgs();
    }

    public LeafOverPlainBase() {
    }

    public LeafOverPlainBase(AtomicSerial.GetArg arg) throws IOException {
    }
}
