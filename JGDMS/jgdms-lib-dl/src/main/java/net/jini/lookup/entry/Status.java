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
package net.jini.lookup.entry;

import java.io.IOException;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.PutEntryArg;
import net.jini.core.entry.SerialEntry;
import net.jini.entry.AbstractEntry;

/**
 * The base class from which other status-related entry classes may be
 * derived.
 * 
 * @author Sun Microsystems, Inc.
 *
 * @see StatusBean
 * @see StatusType
 */
@SerialEntry
public abstract class Status extends AbstractEntry implements ServiceControlled
{
    private static final long serialVersionUID = -5193075846115040838L;

    /**
     * Returns the wire field schema of this entry class.
     *
     * @return the wire fields
     */
    public static EntryWireField[] entryForm() {
	return new EntryWireField[] {
	    new EntryWireField("severity", StatusType.class)
	};
    }

    /**
     * Serialization method required by {@link SerialEntry @SerialEntry}.
     *
     * @param arg the destination for field values
     * @param obj the instance to serialize
     * @throws IOException if a field value cannot be written
     */
    public static void serialize(PutEntryArg arg, Status obj) throws IOException {
	arg.put("severity", obj.severity);
	arg.writeArgs();
    }

    /**
     * Deserialization constructor, for the {@code (GetEntryArg)} constructor of
     * a subclass.
     *
     * @param arg the source of field values
     * @throws IOException if a field value cannot be read
     */
    protected Status(GetEntryArg arg) throws IOException {
	severity = arg.get("severity", null, StatusType.class);
    }

    /**
     * Construct an empty Status object.
     */
    protected Status() {
    }

    /**
     * Construct a Status object with the given severity.
     *
     * @param severity the severity level of this status object
     */
    protected Status(StatusType severity) {
	this.severity = severity;
    }

    /**
     * The severity level of this status object.
     *
     * @serial
     */
    public StatusType severity;
}
