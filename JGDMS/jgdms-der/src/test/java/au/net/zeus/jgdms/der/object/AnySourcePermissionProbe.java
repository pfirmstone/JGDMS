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

package au.net.zeus.jgdms.der.object;

import au.net.zeus.jgdms.der.object.fixtures.CountedSource;
import au.net.zeus.jgdms.der.object.fixtures.FixtureLease;
import java.security.AccessControlContext;
import java.security.AllPermission;
import java.security.CodeSource;
import java.security.Permission;
import java.security.PermissionCollection;
import java.security.Permissions;
import java.security.Policy;
import java.security.ProtectionDomain;
import java.util.Collections;
import net.jini.core.constraint.InvocationConstraints;
import net.jini.core.event.EventRegistration;
import net.jini.core.event.RemoteEvent;
import net.jini.io.MarshalledInstance;
import net.jini.core.constraint.MarshallingFormat;
import org.apache.river.api.io.DeSerializationPermission;

/**
 * Runs in a JVM of its own, started by {@code AnySourcePermissionTest}, because a security
 * manager once installed stays installed.
 *
 * <p>The argument is {@code GRANT} or {@code DENY}. The events are marshalled before any
 * security manager exists. The policy installed afterwards grants everything, except that under
 * {@code DENY} the protection domain of {@link CountedSource} (this module's test classes) is
 * refused {@code DeSerializationPermission("ATOMIC")}. {@code RemoteEvent} and
 * {@code EventRegistration} come from jgdms-platform, another domain, so the outer object stays
 * permitted and only its source does not. The security manager enforces
 * {@code DeSerializationPermission} alone, so it takes no part in anything else.
 *
 * <p>Output: one line per event, {@code name DECODED constructed=n} or
 * {@code name REFUSED constructed=n}, or {@code UNSUPPORTED} where a security manager cannot be
 * installed. Any other failure ends the JVM with a stack trace and a non-zero exit.
 */
@SuppressWarnings("removal")
public final class AnySourcePermissionProbe {

    private AnySourcePermissionProbe() {
    }

    public static void main(String[] args) throws Exception {
        boolean deny = "DENY".equals(args[0]);
        CountedSource source = new CountedSource("lookup-service");
        MarshalledInstance event = marshal(
                new RemoteEvent(source, 1L, 2L, (MarshalledInstance) null));
        MarshalledInstance registration = marshal(
                new EventRegistration(5L, source, new FixtureLease(1234L), 9L));

        CodeSource refused = CountedSource.class.getProtectionDomain().getCodeSource();
        try {
            Policy.setPolicy(new Policy() {
                /* A new collection each time: a caller may add to what it is given. */
                @Override
                public PermissionCollection getPermissions(CodeSource codeSource) {
                    return all();
                }

                @Override
                public PermissionCollection getPermissions(ProtectionDomain domain) {
                    return all();
                }

                private PermissionCollection all() {
                    Permissions all = new Permissions();
                    all.add(new AllPermission());
                    return all;
                }

                @Override
                public boolean implies(ProtectionDomain domain, Permission permission) {
                    return !(deny
                            && permission instanceof DeSerializationPermission
                            && "ATOMIC".equals(permission.getName())
                            && refused.equals(domain.getCodeSource()));
                }
            });
            System.setSecurityManager(new SecurityManager() {
                @Override
                public void checkPermission(Permission permission) {
                }

                @Override
                public void checkPermission(Permission permission, Object context) {
                    if (permission instanceof DeSerializationPermission) {
                        ((AccessControlContext) context).checkPermission(permission);
                    }
                }
            });
        } catch (UnsupportedOperationException e) {
            System.out.println("UNSUPPORTED");
            return;
        }
        report("RemoteEvent", event, RemoteEvent.class);
        report("EventRegistration", registration, EventRegistration.class);
    }

    private static MarshalledInstance marshal(Object value) throws Exception {
        return new MarshalledInstance(value, Collections.EMPTY_SET,
                new InvocationConstraints(MarshallingFormat.ATOMIC_DER, null));
    }

    private static void report(String name, MarshalledInstance mi, Class<?> type) throws Exception {
        CountedSource.CONSTRUCTED.set(0);
        String outcome;
        try {
            mi.get(false, type);
            outcome = " DECODED";
        } catch (Exception e) {
            if (!refusedByPermission(e)) {
                throw e;
            }
            outcome = " REFUSED";
        }
        System.out.println(new StringBuilder(name).append(outcome)
                .append(" constructed=").append(CountedSource.CONSTRUCTED.get()));
    }

    /* Only the ATOMIC gate counts: any other SecurityException ends the probe with a trace. */
    private static boolean refusedByPermission(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof SecurityException && c.getMessage() != null
                    && c.getMessage().contains(DeSerializationPermission.class.getName())
                    && c.getMessage().contains("ATOMIC")) {
                return true;
            }
        }
        return false;
    }
}
