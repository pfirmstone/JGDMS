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
 *
 * <p>A key holds no copy of its joined form: {@link #toString()} makes one
 * each time.  A key that kept its own joined copy took the length of its
 * names again for every method and every call of a class file, however often
 * the class file used the same names (review of 2026-12-23; measured through
 * {@code JarAnalyzer.analyze}, DirtyChai JDK 27, NameLengthCostTest).  The
 * three parts are the strings ASM hands out, one for each constant of the
 * class file, so a key costs the same whatever their length.
 */
final class MethodKey implements Comparable<MethodKey> {

    final String owner;
    final String name;
    final String descriptor;
    /** The hash code of the joined form. */
    private final int hash;

    MethodKey(String owner, String name, String descriptor) {
        this.owner = owner;
        this.name = name;
        this.descriptor = descriptor;
        // String.hashCode of a + b is hash(a) * 31^length(b) + hash(b), and a
        // String keeps its own hash code, so this reads no character twice.
        int h = owner.hashCode() * 31 + '/';
        h = h * powerOf31(name.length()) + name.hashCode();
        h = h * 31 + '/';
        this.hash = h * powerOf31(descriptor.length()) + descriptor.hashCode();
    }

    /** 31 to the power {@code exponent}, as {@code int} arithmetic gives it. */
    private static int powerOf31(int exponent) {
        int result = 1;
        int square = 31;
        for (int e = exponent; e > 0; e >>>= 1) {
            if ((e & 1) != 0) {
                result *= square;
            }
            square *= square;
        }
        return result;
    }

    /** The static initialiser of the class {@code owner}. */
    static MethodKey initialiser(String owner) {
        return new MethodKey(owner, "<clinit>", "()V");
    }

    /** Whether this is a static initialiser. */
    boolean isInitialiser() {
        return "<clinit>".equals(name) && "()V".equals(descriptor);
    }

    /** The length of the joined form. */
    int length() {
        return owner.length() + name.length() + descriptor.length() + 2;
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
        return hash == other.hash
                && name.equals(other.name) && owner.equals(other.owner) && descriptor.equals(other.descriptor);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public int compareTo(MethodKey other) {
        // Where the parts line up, the joined forms first differ where the
        // parts do, and no joined form is needed.
        if (owner.equals(other.owner)) {
            if (name.equals(other.name)) {
                return descriptor.compareTo(other.descriptor);
            }
            if (name.length() == other.name.length()) {
                return name.compareTo(other.name);
            }
        } else if (owner.length() == other.owner.length()) {
            return owner.compareTo(other.owner);
        }
        int order = toString().compareTo(other.toString());
        if (order != 0) {
            return order;
        }
        // A part holding a slash can make two keys join alike.  With the same
        // joined form, owner and name, the descriptors are the same too.
        order = owner.compareTo(other.owner);
        return order != 0 ? order : name.compareTo(other.name);
    }

    /** The joined form, {@code owner/name/descriptor}; made anew at each call. */
    @Override
    public String toString() {
        return new StringBuilder(length())
                .append(owner).append('/').append(name).append('/').append(descriptor).toString();
    }
}
