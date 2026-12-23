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
package au.net.zeus.jgdms.bae;

/**
 * A method, or a call of one, as the call graph holds it: owner, name and
 * descriptor kept apart, as ASM supplies them.  Two keys are equal only if all
 * three are.
 *
 * <p>The graph used to hold the three joined by {@code '/'} and cut them out
 * again where they were needed.  No cut is right for every class file: the
 * descriptor holds slashes of its own, a method name may hold {@code '('}
 * (Kotlin's backtick names do) and a class file that a JVM refuses, which ASM
 * reads, may hold a slash in a method name.  Two cuts were wrong in turn
 * (reviews of 2026-12-23).
 *
 * <p>{@link #toString()} gives the joined form, {@code owner/name/descriptor},
 * which reports and {@link BlockingSinkRegistry} use.  Its hash is this key's
 * hash, and keys are ordered as the joined strings are.  So a hash map or set
 * of keys is walked as one of the joined strings would be, and where many keys
 * share a hash code it finds one by that order, not by trying each in turn
 * (without the order, lookups of such keys slowed down badly and the walk
 * order changed from run to run: review of 2026-12-23).  Two keys that join
 * alike are not equal and are ordered by owner and then name.
 */
final class MethodKey implements Comparable<MethodKey> {

    final String owner;
    final String name;
    final String descriptor;
    private final String joined;

    MethodKey(String owner, String name, String descriptor) {
        this.owner = owner;
        this.name = name;
        this.descriptor = descriptor;
        this.joined = new StringBuilder(owner.length() + name.length() + descriptor.length() + 2)
                .append(owner).append('/').append(name).append('/').append(descriptor).toString();
    }

    /** The static initialiser of the class {@code owner}. */
    static MethodKey initialiser(String owner) {
        return new MethodKey(owner, "<clinit>", "()V");
    }

    /** Whether this is a static initialiser. */
    boolean isInitialiser() {
        return "<clinit>".equals(name) && "()V".equals(descriptor);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MethodKey)) {
            return false;
        }
        MethodKey other = (MethodKey) o;
        return name.equals(other.name) && owner.equals(other.owner) && descriptor.equals(other.descriptor);
    }

    @Override
    public int hashCode() {
        return joined.hashCode();
    }

    @Override
    public int compareTo(MethodKey other) {
        int order = joined.compareTo(other.joined);
        if (order != 0) {
            return order;
        }
        // A part holding a slash can make two keys join alike.  With the same
        // joined form, owner and name, the descriptors are the same too.
        order = owner.compareTo(other.owner);
        return order != 0 ? order : name.compareTo(other.name);
    }

    @Override
    public String toString() {
        return joined;
    }
}
