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

package org.apache.river.norm.proxy;

import java.io.IOException;
import java.io.InvalidObjectException;
import net.jini.export.ProxyAccessor;
import net.jini.id.ReferentUuid;
import net.jini.id.ReferentUuids;
import net.jini.id.Uuid;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;

/**
 * Defines an abstract class that supplies basic referent UUID and
 * serialization behavior for Norm proxies.
 *
 * @author Sun Microsystems, Inc.
 * @since 2.0
 */
@AtomicSerial
abstract class AbstractProxy implements ReferentUuid, ProxyAccessor {

    /**
     * The server.
     */
    final NormServer server;

    /**
     * The unique identifier for this proxy.
     */
    final Uuid uuid;

    public static SerialForm[] serialForm() {
        return new SerialForm[] {
            new SerialForm("server", NormServer.class),
            new SerialForm("uuid", Uuid.class)
        };
    }

    public static void serialize(PutArg arg, AbstractProxy o) throws IOException {
        arg.put("server", o.server);
        arg.put("uuid", o.uuid);
        arg.writeArgs();
    }

    /**
     * Reads {@code server} for the invariant check of a subclass. {@code GetArg} resolves a
     * name in the serial namespace of the class that calls it, so this read has to be made
     * in {@code AbstractProxy}: made by a subclass it reads the subclass's own record, which our
     * writers never give this field but a peer can.
     */
    static NormServer readServer(GetArg arg) throws IOException, ClassNotFoundException {
        return arg.get("server", null, NormServer.class);
    }

    /** Creates an instance of this class. */
    AbstractProxy(NormServer server, Uuid uuid) {
	this(server, uuid, check(server, uuid));
    }
    
    private AbstractProxy(NormServer server, Uuid uuid, boolean check){
	this.server = server;
	this.uuid = uuid;
    }
    
    AbstractProxy(GetArg arg) throws IOException, ClassNotFoundException {
	this(arg.get("server", null, NormServer.class),
	    arg.get("uuid", null, Uuid.class),
	    check(arg));
    }
    
    private static boolean check(NormServer server, Uuid uuid) {
	if (server == null) {
	    throw new NullPointerException("server cannot be null");
	} else if (uuid == null) {
	    throw new NullPointerException("uuid cannot be null");
	}
	return true;
    }

    private static boolean check(GetArg arg) throws IOException, ClassNotFoundException {
	NormServer server = arg.get("server", null, NormServer.class);
	Uuid uuid = arg.get("uuid", null, Uuid.class);
	if (server == null || uuid == null) {
	    throw new InvalidObjectException(
		"server and uuid must be non-null");
	}
	return true;
    }

    /** Returns true if the object has the same UUID as this instance. */
    public boolean equals(Object object) {
	return ReferentUuids.compare(this, object);
    }

    /** Returns a hash code for this object. */
    public int hashCode() {
	return uuid.hashCode();
    }

    /* -- Implement ReferentUuid -- */

    /* inherit javadoc */
    public Uuid getReferentUuid() {
	return uuid;
    }
    
    @Override
    public Object getProxy() {
	return server;
    }
}
