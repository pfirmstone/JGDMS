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

/**
 * An {@code @AtomicSerial} class that declares no parameters, yet whose constructor asks for
 * the name {@code extra} both as a value and as undeclared bytes. Since {@code extra} is not
 * a parameter of the class, the value read must be the default and nothing may be decoded;
 * the bytes a peer sent under that name are available for inspection.
 */
@AtomicSerial
public final class UndeclaredReader {

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[0];
    }

    public static void serialize(AtomicSerial.PutArg arg, UndeclaredReader o) throws IOException {
        arg.writeArgs();
    }

    private final Object value;
    private final boolean defaulted;
    private final byte[] bytes;

    public UndeclaredReader() {
        this.value = null;
        this.defaulted = true;
        this.bytes = null;
    }

    public UndeclaredReader(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
        this.value = arg.get("extra", null);
        this.defaulted = arg.defaulted("extra");
        this.bytes = arg.undeclared("extra");
    }

    /** What {@code get("extra", null)} returned. */
    public Object value() {
        return value;
    }

    /** What {@code defaulted("extra")} returned. */
    public boolean defaulted() {
        return defaulted;
    }

    /** What {@code undeclared("extra")} returned. */
    public byte[] bytes() {
        return bytes;
    }
}
