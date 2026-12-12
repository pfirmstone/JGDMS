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

/**
 * Records whether {@link InitRecorder}'s static initialiser has run. Kept in its own class so
 * that reading the flag does not initialise {@code InitRecorder}.
 */
public final class InitProbe {

    /** Set by {@code InitRecorder}'s static initialiser. */
    public static volatile boolean initRecorderInitialised;

    /** Set by {@code InitRecorderTop}'s static initialiser. */
    public static volatile boolean initRecorderTopInitialised;

    /** Set by {@code InitEnum}'s static initialiser. */
    public static volatile boolean initEnumInitialised;

    private InitProbe() { }
}
