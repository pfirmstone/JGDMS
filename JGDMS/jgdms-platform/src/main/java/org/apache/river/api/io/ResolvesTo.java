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
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.apache.river.api.io;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the type that the {@code readResolve()} of an {@link AtomicSerial} class
 * implementing {@link Resolve} returns, where that type is not the class itself.
 * <p>
 * {@code readResolve()} cannot declare it: Java serialization finds the method only with
 * the return type {@code Object}, so a narrower return type would stop it being called.
 * <p>
 * An Atomic DER decoder admits a peer-named class into a slot only where a declaration of
 * the receiver's bounds it. A class that carries this annotation is admitted where the slot
 * can hold a {@link #value()}, and the object its {@code readResolve()} returns is then
 * checked against the slot. A {@code Resolve} class without it (and without a narrower
 * return type) is admitted only as itself, where the slot is declared as the class or one
 * of its supertypes.
 * <p>
 * By carrying this annotation a class states that its {@code (GetArg)} constructor may run
 * while decoding any slot of the declared type: the constructor must check its arguments
 * and must not act on them.
 * <p>
 * It differs from {@link Serializer}, which marks the serializers of the platform's own
 * closed registry; a class outside that registry that carries {@code @Serializer} stands in
 * for nothing.
 *
 * @since 4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ResolvesTo {

    /**
     * The type the annotated class's {@code readResolve()} returns. A type that every
     * object satisfies ({@code Object}, {@code Serializable}) bounds nothing and admits the
     * class nowhere.
     *
     * @return the resolved type
     */
    Class<?> value();
}
