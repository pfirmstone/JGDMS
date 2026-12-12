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
package au.net.zeus.jgdms.der.object;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import au.net.zeus.jgdms.der.getarg.ResolutionContext;
import java.io.IOException;
import java.io.ObjectStreamException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.Resolve;
import org.apache.river.api.io.ResolvesTo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CL-LATTICE-0041: {@code @ResolvesTo} states, on the class itself, the type a {@code Resolve}
 * class's {@code readResolve()} returns where that method must be declared {@code Object}. The
 * class is admitted where the slot can hold that type, and what it resolves to is then checked
 * against the slot. Each refusal asserts the message and the constructor flag.
 */
class ResolvesToAdmissionTest {

    public interface Shape {
        String name();
    }

    public interface Unrelated {
    }

    public static final class ShapeImpl implements Shape {
        private final String name;

        ShapeImpl(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }
    }

    /** Declares {@code Object}, resolves to a {@link Shape}, and says so. */
    @AtomicSerial
    @ResolvesTo(Shape.class)
    public static final class HonestlyAnnotated implements Resolve {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, HonestlyAnnotated o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public HonestlyAnnotated(String text) {
            this.text = text;
        }

        public HonestlyAnnotated(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object readResolve() throws ObjectStreamException {
            return new ShapeImpl(text);
        }
    }

    /** Declares {@code Object}, and annotates {@code Object}: that bounds nothing. */
    @AtomicSerial
    @ResolvesTo(Object.class)
    public static final class AnnotatedAsObject implements Resolve {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, AnnotatedAsObject o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public AnnotatedAsObject(String text) {
            this.text = text;
        }

        public AnnotatedAsObject(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object readResolve() throws ObjectStreamException {
            return new ShapeImpl(text);
        }
    }

    /** Annotates {@link Shape} but returns a String: the annotation lies. */
    @AtomicSerial
    @ResolvesTo(Shape.class)
    public static final class LyingAnnotation implements Resolve {
        static final AtomicBoolean DECODED = new AtomicBoolean(false);

        public static AtomicSerial.SerialForm[] serialForm() {
            return new AtomicSerial.SerialForm[] {new AtomicSerial.SerialForm("text", String.class)};
        }

        public static void serialize(AtomicSerial.PutArg arg, LyingAnnotation o) throws IOException {
            arg.put("text", o.text);
            arg.writeArgs();
        }

        private final String text;

        public LyingAnnotation(String text) {
            this.text = text;
        }

        public LyingAnnotation(AtomicSerial.GetArg arg) throws IOException, ClassNotFoundException {
            DECODED.set(true);
            this.text = (String) arg.get("text", null);
        }

        @Override
        public Object readResolve() throws ObjectStreamException {
            return "not a Shape: " + text;
        }
    }

    @BeforeEach
    void reset() {
        HonestlyAnnotated.DECODED.set(false);
        AnnotatedAsObject.DECODED.set(false);
        LyingAnnotation.DECODED.set(false);
    }

    private static String messages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getMessage()).append(" | ");
        }
        return sb.toString();
    }

    private static Object decodeInto(byte[] bytes, Class<?> slot) throws Exception {
        return ObjectCodec.decodeNested(bytes, slot, 0, null, ResolutionContext.NONE);
    }

    // ---- the annotation bounds the class ----------------------------------------------------

    @Test
    void anAnnotatedClassIsAdmittedInASlotThatCanHoldWhatItResolvesTo() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(new HonestlyAnnotated("sq"), "s", 0);
        assertFalse(HonestlyAnnotated.DECODED.get(), "encode must not trip the decode probe");
        Object back = decodeInto(bytes, Shape.class);
        assertTrue(HonestlyAnnotated.DECODED.get(), "control: admitted, so constructed");
        assertInstanceOf(Shape.class, back);
        assertEquals("sq", ((Shape) back).name(), "the slot receives the resolved object");
    }

    @Test
    void anAnnotatedClassIsRefusedInASlotDeclaredAnUnrelatedInterface() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(new HonestlyAnnotated("sq"), "s", 0);
        Throwable t = assertThrows(Throwable.class, () -> decodeInto(bytes, Unrelated.class));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared '"
                + Unrelated.class.getName() + "'"), messages(t));
        assertFalse(HonestlyAnnotated.DECODED.get(), "the constructor must not have run");
    }

    // ---- an annotation that bounds nothing admits the class nowhere -------------------------

    @Test
    void aClassAnnotatedAsObjectIsRefusedInASlotDeclaredAnInterface() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(new AnnotatedAsObject("sq"), "s", 0);
        assertFalse(AnnotatedAsObject.DECODED.get(), "encode must not trip the decode probe");
        Throwable t = assertThrows(Throwable.class, () -> decodeInto(bytes, Shape.class));
        assertTrue(messages(t).contains("is not admissible into a nested slot declared '"
                + Shape.class.getName() + "'"), messages(t));
        assertFalse(AnnotatedAsObject.DECODED.get(), "the constructor must not have run");
    }

    @Test
    void controlAClassAnnotatedAsObjectIsAdmittedInAnObjectSlot() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(new AnnotatedAsObject("sq"), "s", 0);
        Object back = decodeInto(bytes, Object.class);
        assertTrue(AnnotatedAsObject.DECODED.get(), "control: a slot that bounds nothing admits it");
        assertInstanceOf(Shape.class, back);
    }

    // ---- what it resolves to is checked against the slot ------------------------------------

    @Test
    void aClassWhoseReadResolveReturnsOtherThanItsAnnotatedTypeIsRefusedAfterResolve() throws Exception {
        byte[] bytes = ObjectCodec.encodeNested(new LyingAnnotation("sq"), "s", 0);
        assertFalse(LyingAnnotation.DECODED.get(), "encode must not trip the decode probe");
        Throwable t = assertThrows(Throwable.class, () -> decodeInto(bytes, Shape.class));
        assertTrue(messages(t).contains("resolved to"), messages(t));
        assertTrue(LyingAnnotation.DECODED.get(),
                "the class is admitted by its annotation, so it is constructed before the result is checked");
    }
}
