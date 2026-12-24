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

package au.net.zeus.jgdms.cel;

import au.net.zeus.jgdms.cel.eval.CandidateProjection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A value of the expression language's type system (JGDMS-STD-011 §4.1).
 * Every evaluation yields either a {@code CelValue} or a {@link CelError}
 * (see {@link EvalOutcome}) -- never anything else.
 * <p>
 * {@code double} values ({@link DoubleV}) are stored as the exact IEEE-754
 * binary64 bit pattern. Record-generated {@code equals}/{@code hashCode} for
 * a {@code double} component go through {@code Double.compare}, which
 * distinguishes signed zero but collapses every NaN payload into one
 * (measured: {@code ListVNaNPayloadBoundaryTest.recordEqualsCannotSeeNaNPayload}).
 * A check of §4.3.4 canonicalization must therefore read
 * {@code Double.doubleToRawLongBits}, not {@code equals}. Language-level
 * {@code ==}/{@code !=} on {@code double} is implemented separately in the
 * evaluator per §4.3.3/§4.3.4, and MUST NOT be confused with this Java-level
 * {@code equals}.
 */
public sealed interface CelValue {

    CelType type();

    record BoolV(boolean value) implements CelValue {
        @Override public CelType type() { return CelType.BOOL; }
    }

    record IntV(long value) implements CelValue {
        @Override public CelType type() { return CelType.INT; }
    }

    record DoubleV(double value) implements CelValue {
        @Override public CelType type() { return CelType.DOUBLE; }

        /**
         * The canonical quiet-NaN bit pattern JGDMS-STD-011 §4.3.4 requires
         * at every boundary where a {@code double} leaves the evaluator (a
         * transform result being DER-encoded, a conformance-suite
         * observation): {@code 0x7FF8000000000000}. Non-NaN values
         * (including {@code -0.0} and {@code +-Inf}) are returned unchanged,
         * with their exact bit pattern.
         */
        public static final long CANONICAL_NAN_BITS = 0x7FF8000000000000L;

        /** Returns this value, or the canonical quiet NaN if this value is any NaN payload. Never mutates -- returns a new instance only when canonicalization actually changes something. */
        public DoubleV canonicalizedForResultBoundary() {
            if (Double.isNaN(value)) {
                double canonical = Double.longBitsToDouble(CANONICAL_NAN_BITS);
                if (Double.doubleToRawLongBits(value) == CANONICAL_NAN_BITS) return this;
                return new DoubleV(canonical);
            }
            return this;
        }
    }

    record StringV(String value) implements CelValue {
        public StringV {
            if (value == null) throw new NullPointerException("value");
        }
        @Override public CelType type() { return CelType.STRING; }
    }

    record BytesV(byte[] value) implements CelValue {
        public BytesV {
            if (value == null) throw new NullPointerException("value");
        }
        @Override public CelType type() { return CelType.BYTES; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof BytesV other)) return false;
            return Arrays.equals(value, other.value);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return new StringBuilder("BytesV[").append(value.length)
                .append(" bytes]").toString();
        }
    }

    /** The single value {@code null_t} may take (JGDMS-STD-011 §4.6). */
    record NullV() implements CelValue {
        public static final NullV INSTANCE = new NullV();
        @Override public CelType type() { return CelType.NULL_T; }
    }

    /**
     * A homogeneous finite sequence of scalar values (§4.7). {@code
     * elementType} is one of {@code BOOL/INT/DOUBLE/STRING/BYTES} -- never
     * {@code NULL_T}, {@code LIST}, or {@code OBJECT} (§5.3.2's element-type
     * restriction). The constructor enforces it for a list element only;
     * the tag, a null element and an object element are the constructing
     * code's to get right.
     * <p>
     * The constructor refuses a list as an element. STD-011 owner's decision
     * (Chisel, 2026-12-24, with the operator's support; rev4 §4.7): a list
     * nested in a list is refused at projection until a producer needs one;
     * it would carry doubles past the one-level NaN canonicalisation at the
     * result boundary, and recursing has no depth bound. An object element
     * is NOT refused: §4.7 lets a collection of objects be projected for
     * {@code has()}, and an undecodable object anywhere in a candidate is the
     * projection's to report at the root (§8.1 item 2, rev4), so it cannot
     * hide inside a list. A projection that builds a nested list therefore
     * fails, and should fail closed. A projection that
     * builds its values up front has to turn this exception into an
     * undecodable root itself. Thrown from inside {@code fieldValue}, it
     * leaves {@code evaluate} as an exception and not as one of the closed
     * errors (measured 2026-12-24, both evaluators), so the host has to
     * treat an exception from an evaluation as no-match.
     */
    record ListV(CelType elementType, List<CelValue> elements) implements CelValue {
        public ListV {
            if (elementType == null) throw new NullPointerException("elementType");
            if (elements == null) throw new NullPointerException("elements");
            elements = List.copyOf(elements);
            for (CelValue element : elements) {
                if (element instanceof ListV) {
                    throw new IllegalArgumentException(new StringBuilder("ListV: a ")
                            .append(element.type()).append(" element is not allowed (§4.7)").toString());
                }
            }
        }
        @Override public CelType type() { return CelType.LIST; }

        /**
         * Returns this list, or a copy whose NaN elements are the canonical
         * quiet NaN, for a {@code list<double>} leaving the evaluator
         * (STD-011 §4.3.4: "a double" leaving at a boundary, with no
         * exemption for one inside a list; §9.1's bit-for-bit clause would
         * fail between evaluators that disagreed). Non-NaN elements keep
         * their exact bits. Never mutates; returns {@code this} when no
         * element changes.
         * <p>
         * The evaluators call this once, on the value the evaluation returns
         * (D-354), not at every node or field load: no operator reads a NaN's
         * payload, so a list's bits matter only where it leaves, and a scan
         * per field reference is O(n) work the cost model does not charge.
         * <p>
         * The scan reads each element's class and never {@code elementType}:
         * the constructor does not check that the elements match the tag, so
         * a tag-keyed shortcut would let a NaN payload out inside a list
         * tagged with another type (review of D-354, 2026-12-23). The cost is
         * one pass over a list result per evaluation.
         * <p>
         * The scan is one level deep, which is enough because the
         * constructor refuses a list element. An object element is opaque,
         * like an object result: the §9.5 result encoder canonicalises what
         * it encodes inside one (STD-011 rev4, owner's decision). Recursing was
         * rejected (second review of D-354, 2026-12-23): the depth would be
         * whatever the projection built, with no ceiling in this module.
         */
        public ListV canonicalizedForResultBoundary() {
            List<CelValue> copy = null;
            for (int i = 0, n = elements.size(); i < n; i++) {
                CelValue element = elements.get(i);
                if (element instanceof DoubleV d) {
                    DoubleV canonical = d.canonicalizedForResultBoundary();
                    if (canonical != d) {
                        if (copy == null) copy = new ArrayList<>(elements);
                        copy.set(i, canonical);
                    }
                }
            }
            return copy == null ? this : new ListV(elementType, copy);
        }
    }

    /**
     * An opaque nested field map (a nested {@code @AtomicSerial} object).
     * Supports only field selection and {@code has()} (§8.4) -- the
     * evaluator navigates {@code projection} per {@link CandidateProjection}
     * rather than this class exposing any further structure.
     */
    record ObjectV(CandidateProjection projection) implements CelValue {
        public ObjectV {
            if (projection == null) throw new NullPointerException("projection");
        }
        @Override public CelType type() { return CelType.OBJECT; }
    }
}
