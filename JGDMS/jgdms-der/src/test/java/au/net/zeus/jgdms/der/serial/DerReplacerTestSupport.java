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

package au.net.zeus.jgdms.der.serial;

/**
 * Test-tree access to {@link DerReplacer}'s package-private registry seam, for tests in other
 * packages that need a fixture {@code @Serializer} to be a registered one. Every caller must
 * {@link #reset()} (a {@code finally} block or {@code @AfterEach}) so that no registration
 * outlives its test.
 */
public final class DerReplacerTestSupport {

    private DerReplacerTestSupport() {
    }

    /** Adds {@code (type -> serializer)} to the registry, over the production set. */
    public static void register(Class<?> type, Class<?> serializer) {
        DerReplacer.registerForTest(type, serializer);
    }

    /** Restores the closed production registry. */
    public static void reset() {
        DerReplacer.resetForTest();
    }
}
