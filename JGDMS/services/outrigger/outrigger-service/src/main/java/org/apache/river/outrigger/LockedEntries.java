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
package org.apache.river.outrigger;

import java.util.AbstractSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import net.jini.id.Uuid;

/**
 * The IDs of the entries an ifExists query waits for: each matches its
 * template and may yet satisfy it. The query answers that nothing matches
 * once the set is empty.
 * <p>
 * An entry the query's filter has rejected can never satisfy it, as an
 * entry's content does not change. It leaves the set and stays out: a
 * watcher may be given a transition earlier than the one that had the entry
 * rejected, and would otherwise wait for it again.
 * <p>
 * <code>remove</code> is for an entry gone from the space. It cannot be
 * added again, so a rejection of it is forgotten.
 * <p>
 * Not thread safe; the watcher that owns it guards it.
 */
final class LockedEntries extends AbstractSet<Uuid> {

    private final Set<Uuid> ids;

    private final Set<Uuid> rejected = new HashSet<Uuid>();

    /**
     * @param ids the entries found unavailable so far; this object keeps
     *            the set and changes it.
     * @throws NullPointerException if <code>ids</code> is <code>null</code>.
     */
    LockedEntries(Set<Uuid> ids) {
	if (ids == null)
	    throw new NullPointerException("lockedEntries must be non-null");
	this.ids = ids;
    }

    /** The query's filter rejected this entry. */
    void reject(Uuid id) {
	rejected.add(id);
	ids.remove(id);
    }

    /**
     * The query's filter rejected this entry, found in the backlog. Its
     * removal may have been processed already, and nothing would then
     * forget the rejection.
     */
    void reject(EntryHandle handle) {
	final Uuid id = handle.rep().id();
	reject(id);
	if (handle.removed())
	    remove(id);
    }

    @Override
    public boolean add(Uuid id) {
	return !rejected.contains(id) && ids.add(id);
    }

    @Override
    public boolean remove(Object id) {
	rejected.remove(id);
	return ids.remove(id);
    }

    @Override
    public Iterator<Uuid> iterator() {
	return ids.iterator();
    }

    @Override
    public int size() {
	return ids.size();
    }
}
