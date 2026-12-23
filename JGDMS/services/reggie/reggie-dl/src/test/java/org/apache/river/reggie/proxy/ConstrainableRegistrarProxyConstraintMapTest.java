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
package org.apache.river.reggie.proxy;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.jini.admin.Administrable;
import net.jini.constraint.BasicMethodConstraints;
import net.jini.core.constraint.ConnectionRelativeTime;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.constraint.MethodConstraints;
import net.jini.core.constraint.RemoteMethodControl;
import net.jini.core.entry.Entry;
import net.jini.core.event.RemoteEvent;
import net.jini.core.event.RemoteEventListener;
import net.jini.core.lookup.ServiceID;
import net.jini.core.lookup.ServiceItem;
import net.jini.core.lookup.ServiceTemplate;
import net.jini.io.MarshalledInstance;
import net.jini.lookup.SafeServiceRegistrar;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

/**
 * Each remote method of the registrar proxy must leave under the constraint the
 * client gave that method. Every client method gets a different constraint, so
 * a missing or crossed method mapping shows as the wrong value at the stub.
 */
public class ConstrainableRegistrarProxyConstraintMapTest {

    public static class Tag implements Entry {
        private static final long serialVersionUID = 1L;
        public String name;

        public Tag() {
        }
    }

    /** Thrown by the stub once it has recorded a call, so no reply is needed. */
    private static final class Reached extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final transient InvocationConstraints constraints;

        Reached(InvocationConstraints constraints) {
            this.constraints = constraints;
        }
    }

    /** A constrainable stub that reports what a call to it would go out under. */
    private static Registrar stub(final MethodConstraints constraints) {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if ("setConstraints".equals(method.getName())) {
                    return stub((MethodConstraints) args[0]);
                }
                throw new Reached(constraints == null ? InvocationConstraints.EMPTY
                        : constraints.getConstraints(method));
            }
        };
        return (Registrar) Proxy.newProxyInstance(
                Registrar.class.getClassLoader(),
                new Class<?>[] {Registrar.class, RemoteMethodControl.class},
                handler);
    }

    private static Object argument(Class<?> type) {
        if (type == ServiceTemplate.class) {
            return new ServiceTemplate(null, null, new Entry[] {new Tag()});
        }
        if (type == ServiceItem.class) {
            return new ServiceItem(null, "service", null);
        }
        if (type == RemoteEventListener.class) {
            return new RemoteEventListener() {
                @Override
                public void notify(RemoteEvent event) {
                }
            };
        }
        // Also an index into the template's one attribute set.
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 1L;
        }
        if (type == String.class) {
            return "name";
        }
        if (type == java.rmi.MarshalledObject.class || type == MarshalledInstance.class) {
            return null;
        }
        throw new AssertionError(new StringBuilder("no argument for ").append(type).toString());
    }

    private static String signature(Method m) {
        StringBuilder sb = new StringBuilder(m.getName()).append('(');
        for (Class<?> type : m.getParameterTypes()) {
            sb.append(type.getSimpleName()).append(' ');
        }
        return sb.append(')').toString();
    }

    @Test
    public void everyRemoteMethodGoesOutUnderItsOwnConstraint() throws Exception {
        List<Method> methods = new ArrayList<Method>();
        for (Method m : SafeServiceRegistrar.class.getMethods()) {
            methods.add(m);
        }
        methods.add(Administrable.class.getMethod("getAdmin"));

        BasicMethodConstraints.MethodDesc[] descs =
                new BasicMethodConstraints.MethodDesc[methods.size()];
        Map<String, String> expected = new TreeMap<String, String>();
        for (int i = 0; i < descs.length; i++) {
            Method m = methods.get(i);
            InvocationConstraints own = new InvocationConstraints(
                    new ConnectionRelativeTime(1000L + i), null);
            descs[i] = new BasicMethodConstraints.MethodDesc(
                    m.getName(), m.getParameterTypes(), own);
            expected.put(signature(m), own.toString());
        }
        // getServiceID is answered from the proxy's own field.
        expected.put(signature(SafeServiceRegistrar.class.getMethod("getServiceID")),
                "no server call");

        Object proxy = new ConstrainableRegistrarProxy(stub(null), new ServiceID(1L, 2L),
                MarshallingFormat.JOSS, null)
                .setConstraints(new BasicMethodConstraints(descs));

        Map<String, String> actual = new TreeMap<String, String>();
        for (Method m : methods) {
            Class<?>[] types = m.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                args[i] = argument(types[i]);
            }
            String sent = "no server call";
            try {
                m.invoke(proxy, args);
            } catch (InvocationTargetException e) {
                if (!(e.getCause() instanceof Reached)) {
                    throw e;
                }
                sent = ((Reached) e.getCause()).constraints.toString();
            }
            actual.put(signature(m), sent);
        }
        assertEquals(expected, actual);
    }
}
