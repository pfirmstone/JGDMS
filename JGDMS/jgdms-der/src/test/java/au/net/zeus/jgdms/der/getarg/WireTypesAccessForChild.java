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
package au.net.zeus.jgdms.der.getarg;

import au.net.zeus.jgdms.der.DerReader;

/**
 * Test support: {@code WireTypes} is package-private, and
 * {@code au.net.zeus.jgdms.der.object.UnderSecurityManagerChild} needs to decode a
 * {@code java.lang.Class} value and a {@code Class[]} through it from another package.
 */
public final class WireTypesAccessForChild {

    private WireTypesAccessForChild() {
    }

    /** One value of {@code wireType}, decoded from {@code wire} with no endpoint resolution. */
    public static Object decode(byte[] wire, String wireType) throws Exception {
        return WireTypes.decode(new DerReader(wire), wireType, ResolutionContext.NONE);
    }
}
