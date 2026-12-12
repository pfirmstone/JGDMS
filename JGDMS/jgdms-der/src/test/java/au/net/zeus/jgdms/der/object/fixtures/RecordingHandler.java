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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;

/**
 * An {@code @AtomicSerial} invocation handler whose decode constructor records that it ran.
 * Used to show that a proxy refused by its slot's declared type never has its handler built.
 */
@AtomicSerial
public final class RecordingHandler implements InvocationHandler {

    /** Set by the {@code (GetArg)} constructor only. */
    public static final AtomicBoolean DECODE_CONSTRUCTED = new AtomicBoolean();

    public static AtomicSerial.SerialForm[] serialForm() {
        return new AtomicSerial.SerialForm[0];
    }

    public static void serialize(AtomicSerial.PutArg arg, RecordingHandler o) throws IOException {
        arg.writeArgs();
    }

    public RecordingHandler() {
    }

    public RecordingHandler(AtomicSerial.GetArg arg) throws IOException {
        DECODE_CONSTRUCTED.set(true);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "equals"   -> proxy == (args != null ? args[0] : null);
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "RecordingProxy";
            default         -> null;
        };
    }
}
