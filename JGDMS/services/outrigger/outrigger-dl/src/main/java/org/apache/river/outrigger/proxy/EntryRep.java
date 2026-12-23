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
package org.apache.river.outrigger.proxy;

import net.jini.core.constraint.MarshallingFormat;
import net.jini.core.entry.Entry;
import net.jini.core.entry.UnusableEntryException;
import net.jini.id.Uuid;
import net.jini.id.UuidFactory;
import net.jini.space.JavaSpace;
import org.apache.river.api.io.AtomicSerial;
import org.apache.river.api.io.AtomicSerial.GetArg;
import org.apache.river.api.io.AtomicSerial.PutArg;
import org.apache.river.api.io.AtomicSerial.SerialForm;
import org.apache.river.api.io.EntryV2Codec;
import org.apache.river.landlord.LeasedResource;
import org.apache.river.logging.Levels;
import org.apache.river.proxy.CodebaseProvider;
import org.apache.river.proxy.MarshalledWrapper;

import java.io.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.rmi.MarshalException;
import java.rmi.UnmarshalException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.ServiceLoader;
import java.util.WeakHashMap;
import java.util.logging.Logger;
import net.jini.core.entry.EntryWireField;
import net.jini.core.entry.GetEntryArg;
import net.jini.core.entry.SerialEntry;

/**
 * An <code>EntryRep</code> object contains a packaged
 * <code>Entry</code> object for communication between the client and a
 * <code>JavaSpace</code>.
 *
 * <h2>EntryRep-v2 (JGDMS-STD-006 EntryRep-v2 amendment)</h2>
 * <p>The v1 {@code MarshalledInstance[] values} array is replaced by a single canonical
 * DER {@code EntryRepV2Body} ({@link #body}). Per-field <em>slice</em> bytes
 * ({@link #sliceBytes}) are cached for matching/indexing: a field's slice bytes are a pure
 * function of the field value alone (context-free), so positional slice-byte comparison in
 * {@link #matches(EntryRep)} preserves v1 template-matching semantics. The DER work is done
 * behind the release-8 {@link EntryV2Codec} SPI, resolved via {@link ServiceLoader} on a
 * DER-capable JVM (the flag-day requirement -- a missing provider fails LOUDLY).
 *
 * @author Sun Microsystems, Inc.
 *
 * @see JavaSpace
 * @see Entry
 */
@AtomicSerial
public class EntryRep implements StorableResource<EntryRep>, LeasedResource {

    /**
     * The most classes the superclass chain of an entry or template may name; the unmarshal constructor
     * refuses a longer one (RL-JGDMS-0377, operator 2026-12-21: "cap at 256"). The chain is client-supplied
     * and the server walks every name of it for each rep it checks, stores or matches; the cap bounds that
     * work for one rep. 256 is far above any real class hierarchy.
     *
     * <p>It does NOT bound the names one message or one client leaves in the server: one batch write of 2000
     * reps of 256 names each was accepted and left 512000 names in the type tree and the hash registry
     * (MEASURED 2026-12-22 at 797cf098a over the real JERI dispatch, review5-fable probe P5). The stream
     * decodes the whole array before this check runs; that is bounded by the stream's input limit, not here.
     *
     * <p>A rep restored from the log is not checked: a log written before the cap may hold a longer chain, and
     * refusing it would stop the space restarting. Such an entry stays in the space but no client can receive
     * it, because this same constructor runs on the client: a read of it fails to unmarshal and a take removes
     * it at the server and then fails (MEASURED 2026-12-22, review5-fable probe P3, 300 names).
     */
    public static final int MAX_SUPERCLASSES = 256;

    /**
     * The canonical {@code EntryRepV2Body} DER bytes (wire + persistence form). Replaces the
     * v1 {@code MarshalledInstance[] values}.
     */
    private volatile byte[] body;

    /**
     * Per-field canonical slice bytes (the byte-equality match unit), derived from
     * {@link #body}. Transient: recomputed by decoding {@link #body} on unmarshal/restore.
     */
    private volatile transient byte[][] sliceBytes;

    /** Per-field wildcard/null marker (true = {@code absent [0]} slice). Transient (derived). */
    private volatile transient boolean[] absent;

    /**
     * The whole {@link EntryV2Codec.Decoded} that {@link #body} decoded to, retained as the
     * <b>design memo B3 &sect;4.2 slice-reuse source</b> (ratified as part of the &sect;4.4
     * package). {@link #sliceBytes} / {@link #absent} alone are not enough to project a
     * candidate's fields: the decode's opaque <em>schema table</em> is required to resolve the
     * candidate's own v2 schema chain, and it used to be discarded — forcing the server-side
     * CEL filter projection to re-run a full {@code O(body)} structural decode per candidate,
     * on query threads and on the single
     * {@code OperationJournal} fan-out thread. Retaining the {@code Decoded} lets
     * {@code EntryProjection.projectReusing} skip that re-decode entirely.
     *
     * <p>Transient and purely derived from {@link #body} — <b>no wire-format change</b>. It is
     * populated only on the two <em>decode</em> constructions (the {@code @AtomicSerial}
     * {@code GetArg} unmarshal ctor and {@link #restore}), i.e. exactly the paths every
     * server-side candidate arrives by; a rep built locally from an {@link Entry} (the client
     * write path, {@link #installBody}) leaves it {@code null} and the projection falls back to
     * decoding {@link #body}.
     */
    private volatile transient EntryV2Codec.Decoded decoded;

    /**
     * The cached decoded v2 <em>schema chain</em>, paired with the exact {@link #decoded}
     * it was derived from. Immutable, all-{@code final}, published only as a
     * fully-constructed whole through the {@code volatile} {@link #entryChainCache} write,
     * so a partially-initialised holder can never be observed.
     *
     * <p>The pairing is the cache's <b>validity proof</b>, not merely a convenience. The
     * chain is a pure function of the {@code Decoded} it came from — it is
     * {@code schemaTable.get(hex(entrySchemaDigest))} decoded, and both of those are
     * {@code final} fields of the (never-mutated) {@code Decoded}. So "this chain belongs to
     * that {@code Decoded}" is exactly "this chain belongs to that body and that
     * {@code entrySchemaDigest}". Validity is therefore <em>re-derived on every read</em>
     * (the {@code source == decoded} identity test in {@link #cachedEntryChain}) rather than
     * merely maintained by clear-site discipline: the instant {@link #decoded} is reassigned
     * or cleared, every previously cached chain stops being served, whether or not the
     * clearing site remembered to null this field. The clears are still written at every
     * such site (belt and braces, and to release the reference).
     */
    private static final class ChainCache {
	/** The {@code Decoded} this chain was derived from; identity-compared, never dereferenced. */
	private final EntryV2Codec.Decoded source;
	/** The decoded chain, OPAQUE: {@code outrigger-dl} is {@code --release 8} and may not name a {@code jgdms-der} type. */
	private final Object chain;

	ChainCache(EntryV2Codec.Decoded source, Object chain) {
	    this.source = source;
	    this.chain = chain;
	}
    }

    /**
     * Lazily-populated memo for the decoded v2 schema chain of {@link #body} — the
     * per-candidate work that survived the design memo B3 &sect;4.2 slice-reuse change.
     *
     * <p>With the {@code Decoded} retained, {@code EntryProjection.buildProjection}'s
     * remaining per-candidate cost is {@code SchemaChain.decodeChain(entryChainBytes)}. That
     * decode is already bounded by the STD-006 &sect;4.5 chain ceilings
     * ({@code maxChainBytes} 64&nbsp;KiB / {@code maxChainRecords} 64), so the ratified
     * &sect;4.4 ceiling holds without this memo — but it re-ran <em>per candidate, per
     * evaluation, over byte-identical input</em>, on query threads and on the single
     * {@code OperationJournal} fan-out thread. Memoising it makes it once-per-rep.
     *
     * <p><b>Transient and purely derived from {@link #body} — no wire-format change</b>,
     * exactly like {@link #decoded}. {@code volatile}: the rep is read concurrently from the
     * confirm window and the journal fan-out thread. There is deliberately <b>no lock</b>: two
     * threads racing to populate it both perform the same idempotent decode of the same bytes
     * and install equivalent chains, and each installs a fully-built {@link ChainCache}, so the
     * race is benign and costs at most one redundant (already-bounded) decode.
     */
    private volatile transient ChainCache entryChainCache;

    /**
     * The memoised decoded schema chain for {@code source}, or {@code null} if nothing valid
     * is cached — in which case the caller decodes it and offers the result to
     * {@link #cacheEntryChain}.
     *
     * <p>Returns a value only when the cached chain was derived from <b>this rep's own
     * current</b> {@link #decoded} AND that is the very {@code Decoded} the caller names.
     * Both conditions are re-tested here on every read, so a chain can never outlive, nor be
     * served across, a body/{@code decoded} (re)assignment — and never for a different
     * {@code entrySchemaDigest}, since the digest is a {@code final} field of the identity-
     * compared {@code Decoded} (see {@link ChainCache}).
     *
     * <p>Opaque {@code Object}: {@code outrigger-dl} compiles {@code --release 8} and may not
     * name {@code jgdms-der}'s {@code SchemaChain} types; the cast lives in the DER-capable
     * {@code EntryProjection}, mirroring {@link EntryV2Codec.Decoded#schemaTable}.
     *
     * <p>{@code final} for the same reason as {@link #decoded()}: a subclass override would be
     * a non-reflective way to hand back a chain that never came from this rep's own body.
     *
     * @param source the {@code Decoded} the caller is projecting from (normally
     *               {@link #decoded()}); {@code null} always yields {@code null}
     * @return the cached chain by reference (MUST NOT be mutated), or {@code null}
     */
    public final Object cachedEntryChain(EntryV2Codec.Decoded source) {
	if (source == null) return null;
	final ChainCache c = entryChainCache;
	if (c == null) return null;
	// Bound to the caller's Decoded ...
	if (c.source != source) return null;
	// ... and to this rep's CURRENT Decoded (so a stale entry is never served even if a
	// clear site were ever missed). Read once; `decoded` is volatile.
	if (c.source != this.decoded) return null;
	return c.chain;
    }

    /**
     * Offers a decoded schema chain for memoisation. Stored only if {@code source} is this
     * rep's own current {@link #decoded} — a chain for anything else is silently refused
     * rather than trusted, so the memo cannot be bound to a foreign body/digest.
     *
     * <p><b>Only successes are offered.</b> The caller must not call this for a failed decode:
     * there is no negative/poisoned entry, so a chain that will not decode fails closed
     * identically on every attempt (never "succeeds" from cache, never serves stale state).
     *
     * <p><b>Trust boundary (documented).</b> Like {@link #decoded()} — which hands back the
     * live decode result by reference — this is an in-JVM, same-trust-domain API for the
     * server-side projection. It is not a validation seam: it does not (and at
     * {@code --release 8} cannot) inspect the chain. A caller able to reach this method
     * already holds {@link #decoded()} itself. The projection's own STD-006 &sect;A.8
     * field-count guard ({@code idx != slices.length}) is nevertheless recomputed from the
     * chain on <em>every</em> projection, cached or not, so a mis-shaped chain still fails
     * closed there rather than mis-projecting.
     *
     * @param source the {@code Decoded} the chain was derived from
     * @param chain  the decoded chain, opaque to this module (see {@link #cachedEntryChain})
     */
    public final void cacheEntryChain(EntryV2Codec.Decoded source, Object chain) {
	if (source == null || chain == null) return;
	if (source != this.decoded) return;	// not derived from our current body => refuse
	// Fully-constructed, all-final holder published by this single volatile write.
	this.entryChainCache = new ChainCache(source, chain);
    }

    /** The 32-byte {@code entrySchemaDigest} (routing/identity; EXCLUDED from matching). */
    private volatile byte[] entrySchemaDigest;

    private volatile String[]	superclasses;	// class names of the superclasses
    private volatile long[]	hashes;		// superclass hashes
    private volatile long	hash;		// hash for the entry class
    private volatile String	className;	// the class ID of the entry
    private volatile String	codebase;	// the codebase for this entry class
    private volatile Uuid	id;		// space-relative storage id
    private volatile transient long	expires;// expiration time

    /**
     * <code>true</code> if the last time this object was unmarshalled
     * integrity was being enforced, <code>false</code> otherwise.
     */
    private volatile transient boolean integrity;

    /** Comparator for sorting fields */
    private static final FieldComparator comparator = new FieldComparator();

    /**
     * This object represents the passing of a <code>null</code>
     * parameter as a template, which is designed to match any entry.
     * When a <code>null</code> is passed, it is replaced with this
     * rep, which is then handled specially in a few relevant places.
     */
    private static final EntryRep matchAnyRep;

    static {
        classHashes = new WeakHashMap<Class,Long>();
	matchAnyRep = makeMatchAny();
    }

    /**
     * Builds the ``match any'' stand-in for a null template. It is never marshalled on
     * the wire, so it is given a schema-less v2 form (empty body/slices/digest) built
     * WITHOUT the {@link EntryV2Codec} SPI -- a null template must work even on a JVM
     * that lacks a DER provider, and it MUST NOT be fed to the DER decode/guard path.
     */
    private static EntryRep makeMatchAny() {
	try {
	    final Entry anon = new Entry() {
		// keeps tests happy
		static final long serialVersionUID = -4244768995726274609L;
	    };
	    EntryRep r = new EntryRep();
	    r.realClass = anon.getClass();
	    r.className = r.realClass.getName();
	    r.codebase = CodebaseProvider.getClassAnnotation(r.realClass);
	    r.body = new byte[0];
	    r.sliceBytes = new byte[0][];
	    r.absent = new boolean[0];
	    r.entrySchemaDigest = new byte[0];
	    r.hash = findHash(r.realClass, true).longValue();
	    r.superclasses = new String[0];
	    r.hashes = new long[0];
	    return r;
	} catch (MarshalException | UnusableEntryException e) {
	    throw new AssertionError(e);
	}
    }

    /**
     * The realClass object is transient because we neither need nor want
     * it reconstituted on the other side.  All we want is to be able to
     * recreate it on the receiving client side.  If it were not transient,
     * not only would an unnecessary object creation occur, but it might
     * force the download of the actual class to the server.
     */
    private volatile transient Class realClass;	// real class of the contained object

    /**
     * Logger for logging information about operations carried out in
     * the client. Note, we hard code "org.apache.river.outrigger" so
     * we don't drag in OutriggerServerImpl to outrigger-dl.jar.
     */
    private static final Logger logger =
	Logger.getLogger("org.apache.river.outrigger.proxy");

    // -------------------------------------------------------------------------
    // EntryRep-v2 codec SPI (flag-day: a DER-capable JVM is required)
    // -------------------------------------------------------------------------

    /** Lazily-resolved EntryV2Codec provider. */
    private static volatile EntryV2Codec CODEC;

    /**
     * Resolves the {@link EntryV2Codec} provider (mirrors {@code MarshalledInstance}'s
     * {@code MarshalFactoryProvider} ServiceLoader dispatch). Fails LOUDLY when no provider
     * is on the classpath -- a v2-born space requires a DER-capable JVM (flag-day), and a
     * silent fallback is exactly the state the flag-day forbids.
     */
    private static EntryV2Codec codec() {
	EntryV2Codec c = CODEC;
	if (c == null) {
	    for (EntryV2Codec candidate : ServiceLoader.load(
		    EntryV2Codec.class, EntryRep.class.getClassLoader())) {
		c = candidate;
		break;
	    }
	    if (c == null) {
		throw new IllegalStateException(message(
		    "EntryRep-v2 requires a DER-capable JVM: no ",
		    EntryV2Codec.class.getName(), " provider found on the classpath",
		    " (jgdms-der). This space is born v2/ATOMIC-DER (flag-day)."));
	    }
	    CODEC = c;
	}
	return c;
    }

    /**
     * Set this entry's generic data to be shared with the <code>other</code>
     * object.  Those fields that are object references that will be the same
     * for all objects of the same type are shared this way.
     * <p>
     * Note that <code>codebase</code> is <em>not</em> shared.  If it were,
     * then the failure of one codebase could make all entries inaccessible.
     * Each entry is usable insofar as the codebase under which it was
     * written is usable.
     * <p>
     * Nothing is shared unless <code>other</code> carries the same class
     * name, class hash, superclass names and superclass hashes as this
     * entry, so sharing saves memory and never changes what an entry says
     * about its class. The chain is the writer's own and the server checks
     * only its hashes, so two entries of one class name can carry different
     * chains. MEASURED 2026-12-21 at 1f8bfa4ac (review4-fable probes P3,
     * P3b, P4): while the first entry of a holder replaced the chain of
     * every later one, one writer's first entry decided which superclass
     * templates found the other writers' entries, and which other class's
     * takers were handed them.
     * @param other object to share this entry's generic data with.
     */
    public synchronized void shareWith(EntryRep other) {
	if (hash != other.hash
	    || className == null || !className.equals(other.className)
	    || !Arrays.equals(superclasses, other.superclasses)
	    || !Arrays.equals(hashes, other.hashes))
	{
	    return;
	}
	className = other.className;
	superclasses = other.superclasses;
	hashes = other.hashes;
    }

    /**
     * Get the entry fields associated with the passed class and put
     * them in a canonical order. The fields are sorted so that fields
     * belonging to a superclasses are before fields belonging to
     * subclasses and within a class fields are ordered
     * lexicographically by their name.
     */
    static private Field[] getFields(Class cl) {
	final Field[] fields = cl.getFields();
	Arrays.sort(fields, comparator);
	return fields;
    }

    /**
     * Cached hash values for all classes we encounter. Weak hash used
     * in case the class is GC'ed from the client's VM.
     */
    static final private WeakHashMap<Class,Long> classHashes;

    /**
     * Lookup the hash value for the given class. If it is not
     * found in the cache, generate the hash for the class and
     * save it.
     */
    static synchronized private Long findHash(Class clazz,
					      boolean marshaling)
	throws MarshalException, UnusableEntryException
    {

	Long hash = classHashes.get(clazz);

	// If hash not cached, calculate it for this class and,
	// recursively, all superclasses
	//
	if (hash == null) {
	    if (clazz.isAnnotationPresent(SerialEntry.class)) {
		hash = computeSerialEntryHash(clazz, marshaling);
	    } else {
		try {
		    Field[] fields = getFields(clazz);
		    MessageDigest md = MessageDigest.getInstance("SHA");
		    DataOutputStream out =
			new DataOutputStream(
			    new DigestOutputStream(new ByteArrayOutputStream(127),
						   md));
		    Class c = clazz.getSuperclass();
		    if (c != Object.class)
			// recursive call
			out.writeLong(findHash(c, marshaling).longValue());

		    // Hash only usable fields, this means that we do not
		    // detect changes in non-usable fields. This should be ok
		    // since those fields do not move between space and client.
		    //
		    for (int i = 0; i < fields.length; i++) {
			if (!usableField(fields[i]))
			    continue;
			out.writeUTF(fields[i].getName());
			out.writeUTF(fields[i].getType().getName());
		    }
		    out.flush();
		    byte[] digest = md.digest();
		    long h = 0;
		    for (int i = Math.min(8, digest.length); --i >= 0; ) {
			h += ((long)(digest[i] & 0xFF)) << (i * 8);
		    }
		    hash = Long.valueOf(h);
		} catch (Exception e) {
		    if (marshaling)
			throw throwNewMarshalException(
			   message("Exception calculating entry class hash for ",
			   clazz), e);
		    else
			throw throwNewUnusableEntryException(
			   message("Exception calculating entry class hash for ",
			   clazz), e);
		}
	    }
	    classHashes.put(clazz, hash);
	}
	return hash;
    }

    /**
     * Computes the SHA-256 hash for a {@code @SerialEntry} class by invoking
     * its {@code entryForm()} method and hashing the wire field names and
     * types.  SHA-256 is used in preference to SHA-1 for forward compatibility.
     */
    static private Long computeSerialEntryHash(Class clazz, boolean marshaling)
	throws MarshalException, UnusableEntryException
    {
	try {
	    Method entryFormMethod = clazz.getMethod("entryForm");
	    EntryWireField[] wireFields = (EntryWireField[]) entryFormMethod.invoke(null);
	    if (wireFields == null || wireFields.length == 0) {
		if (marshaling)
		    throw throwNewMarshalException(
			message(clazz.getName(), ".entryForm() returned null or empty array"), null);
		else
		    throw throwNewUnusableEntryException(
			message(clazz.getName(), ".entryForm() returned null or empty array"), null);
	    }
	    MessageDigest md = MessageDigest.getInstance("SHA-256");
	    DataOutputStream out =
		new DataOutputStream(
		    new DigestOutputStream(new ByteArrayOutputStream(127), md));
	    Class superclass = clazz.getSuperclass();
	    if (superclass != null && superclass != Object.class) {
		out.writeLong(findHash(superclass, marshaling).longValue());
	    }
	    out.writeUTF(clazz.getName());
	    for (EntryWireField wf : wireFields) {
		out.writeUTF(wf.getName());
		out.writeUTF(wf.getType().getName());
	    }
	    out.flush();
	    byte[] digest = md.digest();
	    long h = 0;
	    for (int i = Math.min(8, digest.length); --i >= 0; ) {
		h += ((long)(digest[i] & 0xFF)) << (i * 8);
	    }
	    return Long.valueOf(h);
	} catch (MarshalException | UnusableEntryException e) {
	    throw e;
	} catch (Exception e) {
	    if (marshaling)
		throw throwNewMarshalException(
		    message("Exception calculating @SerialEntry hash for ", clazz), e);
	    else
		throw throwNewUnusableEntryException(
		    message("Exception calculating @SerialEntry hash for ", clazz), e);
	}
    }

    /**
     * Create a serialized form of the entry.  If <code>validate</code> is
     * <code>true</code>, basic sanity checks are done on the class to
     * ensure that it meets the requirements to be an <code>Entry</code>.
     * <code>validate</code> is <code>false</code> only when creating the
     * stand-in object for "match any", which is never actually marshalled
     * on the wire and so which doesn't need to be "proper".
     * <p>
     * EntryRep-v2: the entry is encoded to a single canonical DER
     * {@code EntryRepV2Body} via the {@link EntryV2Codec} SPI (always ATOMIC-DER
     * under the born-immutable flag-day). The {@code format} argument is retained
     * for source compatibility; v2 always encodes ATOMIC-DER regardless (the
     * space's born-format is enforced by {@code SpaceProxy2.repFor}).
     */
    private EntryRep(Entry entry, boolean validate, MarshallingFormat format)
	    throws MarshalException {
	realClass = entry.getClass();
	if (validate)
	    ensureValidClass(realClass);
	className = realClass.getName();
	codebase = CodebaseProvider.getClassAnnotation(realClass);

	try {
	    final EntryV2Codec.Encoded enc;
	    if (realClass.isAnnotationPresent(SerialEntry.class)) {
		enc = encodeSerialEntry(realClass, entry);
	    } else {
		// Reflective path: the SPI reads the usable fields in the single
		// FieldComparator order shared with the server/index.
		enc = codec().encodeReflective(realClass, entry);
	    }
	    installBody(enc.body, enc.sliceBytes, enc.entrySchemaDigest);
	} catch (IOException | RuntimeException e) {
	    /* A marshalling failure isn't guaranteed to surface as IOException
	     * (e.g. a non-DER-encodable field value, or a proxy-typed field --
	     * amendment F1); wrap so this constructor honours its documented
	     * "throws only MarshalException" contract. */
	    throw throwNewMarshalException(
		message("Can't marshal entry of type ", className), e);
	}

	try {
	    hash = findHash(realClass, true).longValue();
	} catch (UnusableEntryException e) {
	    // Will never happen when we pass true to findHash
	    throw new AssertionError(e);
	}

	// Loop through the supertypes, making a list of all superclasses.
	ArrayList<String> sclasses = new ArrayList<String>();
	ArrayList<Long> shashes = new ArrayList<Long>();
	for (Class c = realClass.getSuperclass();
	     c != Object.class;
	     c = c.getSuperclass())
	{
	    try {
		sclasses.add(c.getName());
		shashes.add(findHash(c, true));
	    } catch (ClassCastException cce) {
		break;	// not Serializable
	    } catch (UnusableEntryException e) {
		// Will never happen when we pass true to findHash
		throw new AssertionError(e);
	    }
	}
	superclasses = sclasses.toArray(new String[sclasses.size()]); // safe publication.
	long [] hashes = new long[shashes.size()];
	for (int i=0; i < hashes.length; i++) {
	    hashes[i] = (shashes.get(i)).longValue();
	}
        this.hashes = hashes; // safe publication.
    }

    /**
     * Encodes a {@code @SerialEntry} instance via its static
     * {@code serialize(PutEntryArg, T)} method (positional field values) and its
     * {@code entryForm()} wire metadata, through the {@link EntryV2Codec} SPI.
     */
    private static EntryV2Codec.Encoded encodeSerialEntry(Class realClass, Entry entry)
	    throws MarshalException {
	try {
	    Method entryFormMethod = realClass.getMethod("entryForm");
	    EntryWireField[] wireFields = (EntryWireField[]) entryFormMethod.invoke(null);
	    OutriggerPutEntryArgImpl putArg = new OutriggerPutEntryArgImpl(wireFields);
	    Method serializeMethod = realClass.getMethod("serialize",
		net.jini.core.entry.PutEntryArg.class, realClass);
	    serializeMethod.invoke(null, putArg, entry);
	    Object[] rawValues = putArg.getResult();

	    String[] wireNames = new String[wireFields.length];
	    Class<?>[] wireTypes = new Class<?>[wireFields.length];
	    for (int i = 0; i < wireFields.length; i++) {
		wireNames[i] = wireFields[i].getName();
		wireTypes[i] = wireFields[i].getType();
	    }
	    // superclass names (routing only)
	    ArrayList<String> supers = new ArrayList<String>();
	    for (Class c = realClass.getSuperclass(); c != null && c != Object.class;
		 c = c.getSuperclass()) {
		supers.add(c.getName());
	    }
	    return codec().encodeSerialEntry(realClass.getName(),
		supers.toArray(new String[0]), wireNames, wireTypes, rawValues);
	} catch (InvocationTargetException e) {
	    Throwable cause = e.getCause();
	    if (cause instanceof IOException)
		throw throwNewMarshalException(
		    message("IOException during ", realClass.getName(), ".serialize()"),
		    (IOException) cause);
	    throw throwNewMarshalException(
		message("Exception during ", realClass.getName(), ".serialize()"), e);
	} catch (IOException e) {
	    throw throwNewMarshalException(
		message("Cannot marshal @SerialEntry ", realClass.getName()), e);
	} catch (Exception e) {
	    throw throwNewMarshalException(
		message("Cannot marshal @SerialEntry ", realClass.getName()), e);
	}
    }

    /** Installs the v2 body + derived slice/absent arrays (safe publication). */
    private void installBody(byte[] body, byte[][] slices, byte[] entrySchemaDigest) {
	final boolean[] a = new boolean[slices.length];
	for (int i = 0; i < slices.length; i++) {
	    a[i] = isAbsentSlice(slices[i]);
	}
	this.sliceBytes = slices;
	this.absent = a;
	this.body = body;
	this.entrySchemaDigest = entrySchemaDigest;
	// The retained decode must never outlive the body it was derived from: this
	// path installs a body with no accompanying validating decode, so any decode
	// retained from a prior body (there is none on the current call sites, but
	// this makes it true by construction rather than by call-site discipline).
	// The memoised schema chain is derived from that decode, so it goes with it.
	this.entryChainCache = null;
	this.decoded = null;
    }

    /**
     * A slice is the {@code absent [0]} marker iff its first byte is the context-tag
     * {@code [0]} primitive (0x80). A {@code value [1]} slice starts with 0xA1.
     */
    private static boolean isAbsentSlice(byte[] slice) {
	return slice != null && slice.length > 0 && (slice[0] & 0xFF) == 0x80;
    }

    /**
     * Create a serialized form of the entry with our object's
     * relevant fields set. Retained for source/binary compatibility; callers that
     * must honor a space's configured (born-immutable) marshalling format should use
     * {@link #EntryRep(Entry, MarshallingFormat)} instead -- see {@code SpaceProxy2.repFor}.
     */
    public EntryRep(Entry entry) throws MarshalException {
	this(entry, true, MarshallingFormat.ATOMIC_DER);
    }

    /**
     * Create a serialized form of the entry with our object's relevant
     * fields set. EntryRep-v2 always encodes the space's single born ATOMIC-DER
     * format; the {@code format} argument is retained for source compatibility.
     * @param entry the entry to marshal.
     * @param format the marshalling format (retained for compatibility; v2 = ATOMIC-DER).
     * @throws NullPointerException if <code>format</code> is <code>null</code>.
     */
    public EntryRep(Entry entry, MarshallingFormat format) throws MarshalException {
	this(entry, true, notNull(format));
    }

    private static MarshallingFormat notNull(MarshallingFormat format) {
	if (format == null)
	    throw new NullPointerException("format cannot be null");
	return format;
    }

    /** Joins the parts of an exception or log message as {@code String.valueOf} renders them. */
    private static String message(Object... parts) {
	final StringBuilder sb = new StringBuilder();
	for (Object part : parts) sb.append(part);
	return sb.toString();
    }

    private static boolean checkIntegrity(GetArg arg) throws IOException, ClassNotFoundException {
	byte[] body = (byte[]) arg.get("body", null);
	if (body == null) throw new InvalidObjectException("null body (EntryRep-v2)");
	byte[] entrySchemaDigest = (byte[]) arg.get("entrySchemaDigest", null);
	if (entrySchemaDigest == null) throw new InvalidObjectException("null entrySchemaDigest");
	String[] superclasses = (String[]) arg.get("superclasses", null);
	if (superclasses == null) throw new InvalidObjectException("null superclasses");
	if (superclasses.length > MAX_SUPERCLASSES)
	    throw new InvalidObjectException(message("superclasses.length (",
	        superclasses.length, ") exceeds the cap of ", MAX_SUPERCLASSES,
	        " (RL-JGDMS-0377)"));
	/*
	 * A null element is used as a class name by the server (a null key in its
	 * holder lookup and type tree) and an honest client never sends one.
	 * Reject-only: no repair, and no comparison with the body's own chain.
	 */
	for (int i = 0; i < superclasses.length; i++) {
	    if (superclasses[i] == null)
		throw new InvalidObjectException(message("null superclasses[", i, "]"));
	}
	long[]	hashes = (long[]) arg.get("hashes", null);
	if (hashes == null) throw new InvalidObjectException("null hashes");
	if (hashes.length != superclasses.length)
	    throw new InvalidObjectException(message("hashes.length (",
                hashes.length, ") does not equal  superclasses.length (",
	        superclasses.length, ")"));
	arg.get("hash", 0L);
	String	className = (String) arg.get("className", null);
	if (className == null) throw new InvalidObjectException("null className");
	Object	codebase = arg.get("codebase", null);
	if (codebase != null && !((codebase instanceof String))) throw
		new InvalidObjectException("codebase must be an instance of string");
	Object	id = arg.get("id", null);
	if (id != null && !((id instanceof Uuid))) throw
		new InvalidObjectException("id must be an instance of Uuid");
	return MarshalledWrapper.integrityEnforced(arg);
    }

    public static SerialForm[] serialForm() {
        return new SerialForm[] {
            new SerialForm("body", byte[].class),
            new SerialForm("entrySchemaDigest", byte[].class),
            new SerialForm("superclasses", String[].class),
            new SerialForm("hashes", long[].class),
            new SerialForm("hash", long.class),
            new SerialForm("className", String.class),
            new SerialForm("codebase", String.class),
            new SerialForm("id", Uuid.class)
        };
    }

    public static void serialize(PutArg arg, EntryRep o) throws IOException {
        arg.put("body", o.body);
        arg.put("entrySchemaDigest", o.entrySchemaDigest);
        arg.put("superclasses", o.superclasses);
        arg.put("hashes", o.hashes);
        arg.put("hash", o.hash);
        arg.put("className", o.className);
        arg.put("codebase", o.codebase);
        arg.put("id", o.id);
        arg.writeArgs();
    }

    private EntryRep(GetArg arg, boolean integrity) throws IOException, ClassNotFoundException {
	body = (byte[]) arg.get("body", null);
	entrySchemaDigest = (byte[]) arg.get("entrySchemaDigest", null);
	superclasses = (String[]) arg.get("superclasses", null);
	hashes = (long[]) arg.get("hashes", null);
	hash = arg.get("hash", 0L);
	className = (String) arg.get("className", null);
	codebase = (String) arg.get("codebase", null);
	id = (Uuid) arg.get("id", null);
	this.integrity = integrity;
	// Decode the body to populate the per-field slice/absent arrays used for matching
	// and indexing. A non-v2 body is refused LOUDLY here (the codec rejects version != 2)
	// -- the @AtomicSerial skew guard (an old-proxy body with no "body" field already
	// failed above in checkIntegrity/get).
	if (body != null) {
	    EntryV2Codec.Decoded dec = codec().decode(body);
	    this.sliceBytes = dec.sliceBytes;
	    this.absent = dec.absent;
	    // A memoised chain must never outlive the Decoded it was derived from; this
	    // assigns a NEW Decoded, so anything cached against a prior one goes first.
	    this.entryChainCache = null;
	    this.decoded = dec;	// B3 §4.2 slice-reuse source (see the field doc)
	}
    }

    EntryRep(GetArg arg) throws IOException, ClassNotFoundException {
	this(arg, checkIntegrity(arg));
    }


    /** Used in recovery */
    public EntryRep() { }



    /** Used to look up no-arg constructors.  */
    private final static Class[] noArg = new Class[0];

    /**
     * Ensure that the entry class is valid, that is, that it has appropriate
     * access.  If not, throw <code>IllegalArgumentException</code>.
     * <p>
     * For {@link SerialEntry @SerialEntry} classes, a public
     * {@code (GetEntryArg)} constructor is required instead of a no-arg
     * constructor.
     */
    private static void ensureValidClass(Class c) {
	boolean ctorOK = false;
	try {
	    if (!Modifier.isPublic(c.getModifiers())) {
		throw throwRuntime(new IllegalArgumentException(
		    message("entry class ", c.getName(), " not public")));
	    }
	    if (c.isAnnotationPresent(SerialEntry.class)) {
		Constructor ctor = c.getConstructor(GetEntryArg.class);
		ctorOK = Modifier.isPublic(ctor.getModifiers());
	    } else {
		Constructor ctor = c.getConstructor(noArg);
		ctorOK = Modifier.isPublic(ctor.getModifiers());
	    }
	} catch (NoSuchMethodException e) {
	    ctorOK = false;
	} catch (SecurityException e) {
	    ctorOK = false;
	}
	if (!ctorOK) {
	    String msg = c.isAnnotationPresent(SerialEntry.class)
		? message("entry class ", c.getName(), " needs public (GetEntryArg) constructor")
		: message("entry class ", c.getName(), " needs public no-arg constructor");
	    throw throwRuntime(new IllegalArgumentException(msg));
	}
    }

    /**
     * The <code>EntryRep</code> that marks a ``match any'' request.
     * This is used to represent a <code>null</code> template.
     * @return null object template entry.
     */
    public static EntryRep matchAnyEntryRep() {
	return matchAnyRep;
    }

    /**
     * Return <code>true</code> if the given rep is that ``match any''
     * <code>EntryRep</code>.
     *
     * <p>The class name is compared as well as {@code equals}, because
     * {@code equals} alone (same class hash, same field slices) is also
     * true of a template of any class that has no fields and extends
     * {@code Object}: the legacy hash of such a class is the digest of
     * nothing, which is the stand-in's hash. MEASURED 2026-12-21 at
     * 1f8bfa4ac (EntryRepMatchesTest, fieldless Marker class: both hashes
     * 957977401221134810, 0 fields): such a template was taken for
     * match-any, so it skipped the class-version check of
     * {@code matches} (RL-JGDMS-0376) and matched another version of its
     * class. A stand-in recovered from the log is a copy, not the same
     * object, so identity cannot be the test.
     */
    private static boolean isMatchAny(EntryRep rep) {
	return matchAnyRep.className.equals(rep.className)
	    && matchAnyRep.equals(rep);
    }

    /**
     * @return class name that is used by the ``match any'' EntryRep
     */
    public static String matchAnyClassName() {
	return matchAnyRep.classFor();
    }

    /**
     *
     * @param tmpl
     * @return
     */
    public boolean primeEntryClass(Entry tmpl){
	if (tmpl !=null && className != null && className.equals(tmpl.getClass().getCanonicalName())){
	    realClass = tmpl.getClass();
	    return true;
	}
	return false;
    }

    /**
     * @return An <code>Entry</code> object built out of this
     * <code>EntryRep</code> This is used by the client-side proxy to
     * convert the <code>EntryRep</code> it gets from the space server
     * into the actual <code>Entry</code> object it represents.
     * @throws UnusableEntryException
     *		    One or more fields in the entry cannot be
     *		    deserialized, or the class for the entry type
     *		    itself cannot be deserialized.
     */
    public Entry entry() throws UnusableEntryException {
        String className = ""; // set before any exception can be thrown.
	try {
	    ArrayList badFields = null;
	    ArrayList except = null;
            final Entry entryObj;

            synchronized (this){
                className = this.className;
		if (realClass == null){
		    realClass = CodebaseProvider.loadClass(codebase, className,
                                                   null, integrity, null);
		}
		/* The class name was chosen by whoever wrote the entry, and
		 * so was the hash checked next. Nothing of the class is run
		 * (entryForm(), a constructor, and with either its static
		 * initializer) until it is known to be an entry class.
		 */
		if (!Entry.class.isAssignableFrom(realClass))
		    throw throwNewUnusableEntryException(
			new IncompatibleClassChangeError(
			    message(realClass, " is not an Entry")));
                if (findHash(realClass, false).longValue() != hash)
                    throw throwNewUnusableEntryException(
                        new IncompatibleClassChangeError(message(realClass, " changed")));

		if (realClass.isAnnotationPresent(SerialEntry.class)) {
		    return entryViaSerialEntry(realClass);
		}

		try {
		    entryObj = (Entry) realClass.getDeclaredConstructor().newInstance();
		} catch (NoSuchMethodException e) {
		    throw throwNewUnusableEntryException(
			    new IncompatibleClassChangeError(message(realClass, " changed: ", e.getMessage())));
		} catch (InvocationTargetException e) {
		    throw throwNewUnusableEntryException(
			    new IncompatibleClassChangeError(message(realClass, " changed: ", e.getMessage())));
		}

                final EntryV2Codec.Decoded dec = codec().decode(body);
                Field[] fields = getFields(realClass);

                int fLength = fields.length;
                int nvals = 0;                 // index into the slice array
                int slicesLength = dec.sliceBytes.length;
                for (int i = 0; i < fLength; i++) {
                    Throwable nested = null;
                    try {
                        if (!usableField(fields[i]))
                            continue;

                        byte[] slice = dec.sliceBytes[nvals++];
                        Object value = codec().decodeFieldValue(
                                slice, fields[i].getType(), dec);
                        fields[i].set(entryObj, value);
                    } catch (Throwable e) {
                        nested = e;
                    }

                    if (nested != null) {	// some problem occurred
                        if (badFields == null) {
                            badFields = new ArrayList(fLength);
                            except = new ArrayList(fLength);
                        }
                        badFields.add(fields[i].getName());
                        except.add(nested);
                    }
                }

                /* See if any fields have vanished from the class. */
                if (nvals < slicesLength) {
                    throw throwNewUnusableEntryException(
                            entryObj,
                            null,
                            new Throwable[] {
                                new IncompatibleClassChangeError(message(
                                        "A usable field has been removed from ",
                                        entryObj.getClass().getName(),
                                        " since this EntryRep was created"))
                            });
                }
            }

	    // if there were any bad fields, throw the exception
	    if (badFields != null) {
		String[] bf =
		    (String[]) badFields.toArray(
			new String[badFields.size()]);
		Throwable[] ex =
		    (Throwable[]) except.toArray(new Throwable[bf.length]);
		throw throwNewUnusableEntryException(entryObj, bf, ex);
	    }

	    // everything fine, return the entry
	    return entryObj;
	} catch (InstantiationException e) {
	    throw throwNewUnusableEntryException(e);
	} catch (ClassNotFoundException e) {
	    throw throwNewUnusableEntryException(message("Encountered a ",
		"ClassNotFoundException while unmarshalling ", className), e);
	} catch (IllegalAccessException e) {
	    throw throwNewUnusableEntryException(e);
	} catch (RuntimeException e) {
	    throw throwNewUnusableEntryException(message("Encountered a ",
		"RuntimeException while unmarshalling ", className), e);
	} catch (IOException e) {
	    // Covers MarshalException (findHash), MalformedURLException (loadClass), and a
	    // bad/undecodable v2 body (codec) -- all surface as an UnusableEntryException.
	    throw throwNewUnusableEntryException(message("Encountered an ",
		"IOException while unmarshalling ", className), e);
	} catch (LinkageError e) {
	    /* The class name is the writer's, and a name can fail to link in
	     * the reader. MEASURED 2026-12-22 at 189320f3e (review probes P4,
	     * P5): a name differing only in case from a class in a classpath
	     * directory on a case-insensitive file system gave
	     * NoClassDefFoundError ("wrong name"), and an entry class whose
	     * static initializer throws gave ExceptionInInitializerError. Each
	     * left entry() as an Error, which a caller written to handle
	     * UnusableEntryException does not catch.
	     */
	    throw throwNewUnusableEntryException(e);
	}
    }

    /**
     * Constructs a {@link SerialEntry @SerialEntry} instance using its
     * {@code (GetEntryArg)} constructor, unmarshalling the stored field slices first.
     */
    private Entry entryViaSerialEntry(Class realClass)
	    throws UnusableEntryException {
	try {
	    Method entryFormMethod = realClass.getMethod("entryForm");
	    EntryWireField[] wireFields = (EntryWireField[]) entryFormMethod.invoke(null);
	    final EntryV2Codec.Decoded dec = codec().decode(body);
	    Object[] rawValues = new Object[wireFields.length];
	    for (int i = 0; i < wireFields.length && i < dec.sliceBytes.length; i++) {
		try {
		    rawValues[i] = codec().decodeFieldValue(
			dec.sliceBytes[i], wireFields[i].getType(), dec);
		} catch (Throwable e) {
		    rawValues[i] = null;
		}
	    }
	    GetEntryArg getArg = new OutriggerGetEntryArgImpl(wireFields, rawValues);
	    Constructor ctor = realClass.getConstructor(GetEntryArg.class);
	    return (Entry) ctor.newInstance(getArg);
	} catch (Exception e) {
	    throw throwNewUnusableEntryException(
		message("Exception constructing @SerialEntry ", realClass.getName()), e);
	}
    }

    // inherit doc comment
    @Override
    public int hashCode() {
	return className.hashCode();
    }

    /**
     * To be equal, the other object must by an <code>EntryRep</code> for
     * an object of the same class with the same values for each field.
     * This is <em>not</em> a template match -- see <code>matches</code>.
     *
     * @see #matches
     */
    @Override
    public boolean equals(Object o) {
	if (o == null)
	    return false;
	if (this == o)
	    return true;
	if (!(o instanceof EntryRep))
	    return false;

	EntryRep other = (EntryRep) o;

        synchronized (this){
            // If we're not the same class then we can't be equal
            if (hash != other.hash)
                return false;

            final byte[][] mine = sliceBytes;
            final byte[][] theirs = other.sliceBytes;
            if (mine == null || theirs == null)
                return mine == theirs;
            if (mine.length != theirs.length)
                return false;
            for (int i = 0; i < mine.length; i++) {
                if (!Arrays.equals(mine[i], theirs[i]))
                    return false;
            }
        }

	return true;
    }

    /**
     * Return <code>true</code> if the field is to be used for the
     * entry.  That is, return <code>true</code> if the field isn't
     * <code>transient</code>, <code>static</code>, or <code>final</code>.
     * @throws IllegalArgumentException
     *			The field is not <code>transient</code>,
     *			<code>static</code>, or <code>final</code>, but
     *			is primitive and hence not a proper field for
     *			an <code>Entry</code>.
     */
    static private boolean usableField(Field field) {
	// ignore anything that isn't a public non-static mutable field
	final int ignoreMods =
	    (Modifier.TRANSIENT | Modifier.STATIC | Modifier.FINAL);

	if ((field.getModifiers() & ignoreMods) != 0)
	    return false;

	// if it isn't ignorable, it has to be an object of some kind
	if (field.getType().isPrimitive()) {
	    throw throwRuntime(new IllegalArgumentException(
		message("primitive field, ", field, ", not allowed in an Entry")));
	}

	return true;
    }

    /**
     * @return the ID.
     */
    public Uuid id() {
	return id;
    }

    /**
     * Pick a random <code>Uuid</code> and set our id field to it.
     * @throws IllegalStateException if this method has already
     *         been called.
     */
    public void pickID() {
        synchronized (this){
            if (id != null)
                throw new IllegalStateException("pickID called more than once");
            id = UuidFactory.generate();
        }
    }

    /**
     * Return the packed quick-reject hash contribution for the given field:
     * {@code Arrays.hashCode} of the field's canonical slice bytes, or {@code 0} for a
     * wildcard/null (absent) field. Replaces the v1 {@code value(field).hashCode()}; the
     * slice bytes are the byte-equality match unit, so a v1-matching pair still buckets
     * identically under v2 indexes.
     * @param field the field position.
     * @return the field's slice hash (0 for absent).
     */
    public int sliceHash(int field) {
	final byte[][] s = sliceBytes;
	if (s == null || field >= s.length || absent[field])
	    return 0;
	return Arrays.hashCode(s[field]);
    }

    /**
     * @param field the field position.
     * @return the raw canonical slice bytes for the given field (the byte-equality match
     * unit), or {@code null} if out of range.
     */
    public byte[] sliceBytes(int field) {
	final byte[][] s = sliceBytes;
	if (s == null || field >= s.length)
	    return null;
	return s[field];
    }

    /**
     * @param field the field position.
     * @return {@code true} if the given field is a wildcard (template) / null (stored)
     * -- the {@code absent} marker.
     */
    public boolean isWildcard(int field) {
	final boolean[] a = absent;
	return a == null || field >= a.length || a[field];
    }

    /**
     * @return the number of fields in this kind of entry.
     */
    public int numFields() {
        synchronized (this){
            if (sliceBytes != null) return sliceBytes.length;
        }
	return 0;
    }

    /**
     * @return the class name for this entry.
     */
    public String classFor() {
	return className;
    }

    /**
     * Returns a fresh copy of this rep's canonical {@code EntryRepV2Body} DER
     * bytes (the whole-entry wire body), or an empty array for the schema-less
     * match-any stand-in. Used by the server-side CEL filter admission seam
     * (SOW Part&nbsp;B, unit&nbsp;B1) to derive the template's v2 schema chain
     * class-free from its own wire bytes — the server never loads the entry
     * class. A zero-length result signals a schema-less template (match-any or
     * a null client template), for which a filter is verified schema-lessly.
     *
     * <p>Not {@code final}: {@code FilterAdmissionTest.rejectsUnresolvableTemplateSchema}
     * relies on an anonymous {@code EntryRep} subclass overriding this method to synthesize
     * an unresolvable body, so it is left overridable (unlike {@link #decoded()},
     * {@link #entrySchemaDigest()} and {@link #matches}).
     *
     * @return a copy of the DER body bytes (never {@code null})
     */
    public byte[] bodyBytes() {
	final byte[] b = body;
	return (b == null) ? new byte[0] : b.clone();
    }

    /**
     * This rep's already-decoded {@code EntryRepV2Body} parts — the
     * <b>design memo B3 &sect;4.2 slice-reuse source</b>, ratified in the &sect;4.4 package.
     *
     * <p>Every candidate the server-side CEL filter evaluates arrived here by a decode
     * construction (the {@code @AtomicSerial} {@code GetArg} unmarshal on the write path, or
     * {@link #restore} on the recovery path), each of which already ran the one full,
     * fully-validating structural decode of {@link #body}. Handing that {@code Decoded} back
     * lets {@code EntryProjection.projectReusing} build a projection <em>without</em> re-running
     * an {@code O(body)} structural decode per candidate — a decode that would otherwise run
     * on every evaluation, on query threads and
     * on the single {@code OperationJournal} fan-out thread, charged against nothing but the
     * 8&nbsp;MiB (attacker-controlled, write-time) body ceiling.
     *
     * <p>Returned <b>by reference, not copied</b>: copying it would reinstate the very cost this
     * exists to remove. The returned object and its arrays are shared, effectively-immutable
     * decode output and MUST NOT be mutated by the caller.
     *
     * <p>{@code final}: this accessor is the sole binding of "this {@code Decoded} came from a
     * validating decode" that {@code EntryProjection.projectReusing} relies on. A subclass
     * override would be the one non-reflective way to hand back an unvalidated {@code Decoded}.
     *
     * @return the retained decode result, or {@code null} for a rep that was never decode-
     *         constructed (the client write path, the schema-less match-any stand-in, or a
     *         default-constructed rep not yet restored) — callers MUST fall back to decoding
     *         {@link #bodyBytes()} in that case
     */
    public final EntryV2Codec.Decoded decoded() {
	return decoded;
    }

    /**
     * The 32-byte {@code entrySchemaDigest} of this rep's own v2 schema chain —
     * the stored, pre-decode routing/identity digest installed once at
     * write-time decode (it is <em>excluded</em> from byte-equality matching).
     * Returned directly off the rep without invoking any body decode, so the
     * server-side CEL filter evaluation (SOW Part&nbsp;B, unit&nbsp;B3) can
     * select a candidate's applicable filter(s) by digest <em>before</em> any
     * field projection is decoded (design memo B3 &sect;3, the pre-decode digest
     * source). A zero-length or {@code null} result signals a schema-less
     * match-any stand-in (no concrete schema to key applicability on).
     *
     * @return a copy of the 32-byte digest, or an empty array for a schema-less
     *         / match-any rep (never {@code null})
     */
    public final byte[] entrySchemaDigest() {
	final byte[] d = entrySchemaDigest;
	return (d == null) ? new byte[0] : d.clone();
    }

    /**
     * @return the array names of superclasses of this entry type.
     */
    public String[] superclasses() {
	return superclasses != null ? superclasses.clone() : new String [0];
    }

    /**
     * @return the hash of this entry type.
     */
    public long getHash() {
	return hash;
    }

    /**
     * @return the array of superclass hashes of this entry type.
     */
    public long[] getHashes() {
	return hashes != null ? hashes.clone() : new long[0];
    }

    /**
     * See if the other object matches the template object this
     * represents.  (Note that even though "this" is a template, it may
     * have no wildcards -- a template can have all values.)
     *
     * <p>EntryRep-v2: matching is positional byte-equality over the per-field
     * <em>slice</em> bytes (amendment &sect;A.4). A wildcard (template {@code absent}) field
     * is skipped; every non-wildcard template slice MUST byte-equal the corresponding
     * stored slice. The {@code entrySchemaDigest} and schema table are OUTSIDE the compared
     * region (&sect;A.4.6) -- exactly as v1 compared {@code MarshalledInstance} payload bytes
     * while excluding schema/annotation.
     * <p>The candidate must also carry the version of the template's class that the template names
     * (see {@code isSameClassVersionAs}); a match-any template is exempt.
     * @param other object to check if it matches this objects template.
     * @return true if matches the template object this EntryRep represents.
     */
    public final boolean matches(EntryRep other) {
        synchronized (this){
            if (EntryRep.isMatchAny(this)) return true;
            if (!isSameClassVersionAs(other)) return false;

            final byte[][] mine = sliceBytes;
            final boolean[] wild = absent;
            final byte[][] theirs = other.sliceBytes;
            // The class identity that selects which reps are compared is client-supplied and
            // is not bound to the body, so a candidate can hold fewer slices than the template
            // has fields (board review 2026-11-20, F1). A template value with no candidate
            // slice to equal cannot match; a wildcard there constrains nothing.
            final int theirCount = theirs != null ? theirs.length : 0;
            for (int f = 0; f < mine.length; f++) {
                if (wild[f]) {		// skip wildcards
                    continue;
                }
                if (f >= theirCount) {
                    return false;
                }
                if (!Arrays.equals(mine[f], theirs[f])) {
                    return false;
                }
            }
        }
	return true;	     // no mismatches, so must be OK
    }

    /**
     * Whether {@code other} carries the version of this template's class that this template names
     * (CL-TURNSTILE-0008, RL-JGDMS-0376). The server records no class hash for a template, so without
     * this check a waiting take or read, or a registered notification, is handed an entry written with
     * another version of the template's class whenever the field bytes agree, and the take removes an
     * entry its client cannot use. If {@code other} is of this template's class the two class hashes
     * must be equal. Otherwise this template's class must be one of {@code other}'s superclasses and
     * its hash must equal the hash {@code other} carries at that position. A template whose class is
     * not in {@code other}'s chain is refused. Callers do select such pairs: the type tree and a
     * holder's entries are built from names the clients send, so a scan can offer a template to a
     * candidate whose chain does not hold the template's class (review4-fable F6, probe P3 at
     * 1f8bfa4ac). A pair that is not a type match is not a template match.
     *
     * <p>A match-any template is exempt and is answered before this is called.
     *
     * @param other the candidate entry
     * @return true if {@code other} was written with this template's version of the template's class
     */
    private boolean isSameClassVersionAs(EntryRep other) {
        final String templateClass = className;
        if (templateClass.equals(other.className)) {
            return hash == other.hash;
        }
        final String[] theirNames = other.superclasses;
        final long[] theirHashes = other.hashes;
        if (theirNames == null || theirHashes == null) {
            return false;
        }
        for (int k = 0; k < theirNames.length; k++) {
            if (templateClass.equals(theirNames[k])) {
                return k < theirHashes.length && hash == theirHashes[k];
            }
        }
        return false;
    }

    @Override
    public String toString() {
	return message("EntryRep[", className, "]");
    }

    /**
     * @param otherClass class name of class or interface this is the same or
     * superclass of the object that this EntryRep represents.
     * @return <code>true</code> if this entry represents an object that
     * is at least the type of the <code>otherClass</code>.
     */
    public boolean isAtLeastA(String otherClass) {
        if (otherClass.equals(matchAnyClassName()))
	    // The other is a null template, all entries are at least entry.
	    return true;
        synchronized (this){
            if (className.equals(otherClass))
                return true;
            for (int i = 0; i < superclasses.length; i++)
                if (superclasses[i].equals(otherClass))
                    return true;
            return false;
        }
    }

    /** Comparator for sorting fields. Cribbed from Reggie */
    private static class FieldComparator implements Comparator {
	public FieldComparator() {}

	/** Super before subclass, alphabetical within a given class */
	public int compare(Object o1, Object o2) {
	    Field f1 = (Field)o1;
	    Field f2 = (Field)o2;
	    if (f1 == f2)
		return 0;
	    if (f1.getDeclaringClass() == f2.getDeclaringClass())
		return f1.getName().compareTo(f2.getName());
	    if (f1.getDeclaringClass().isAssignableFrom(
						     f2.getDeclaringClass()))
		return -1;
	    return 1;
	}
    }

    // -------------------------------------------------------
    // Methods required by LeasedResource and StorableResource
    // -------------------------------------------------------

    // inherit doc comment from LeasedResource
    public void setExpiration(long newExpiration) {
	expires = newExpiration;
    }

    // inherit doc comment from LeasedResource
    public long getExpiration() {
	return expires;
    }

    // inherit doc comment from LeasedResource
    // We use the Rep ID as the cookie
    public Uuid getCookie() {
	return id;
    }

    // -------------------------------------
    //  Methods required by StorableResource
    // -------------------------------------

    // inherit doc comment
    public synchronized void store(ObjectOutputStream out) throws IOException {
	final long bits0;
	final long bits1;
	if (id == null) {
	    bits0 = 0;
	    bits1 = 0;
	} else {
	    bits0 = id.getMostSignificantBits();
	    bits1 = id.getLeastSignificantBits();
	}
	out.writeLong(bits0);
	out.writeLong(bits1);
	out.writeLong(expires);
	out.writeObject(codebase);
	out.writeObject(className);
	out.writeObject(superclasses);
	out.writeObject(body);              // EntryRep-v2 body (was: values)
	out.writeObject(entrySchemaDigest);
	out.writeLong(hash);
	out.writeObject(hashes);
    }

    // inherit doc comment
    public synchronized EntryRep restore(ObjectInputStream in)
	throws IOException, ClassNotFoundException
    {
	final long bits0 = in.readLong();
	final long bits1 = in.readLong();
	if (bits0 == 0 && bits1 == 0) {
	    id = null;
	} else {
	    id = UuidFactory.create(bits0, bits1);
	}

	expires      = in.readLong();
	codebase     = (String)in.readObject();
	className    = (String)in.readObject();
	superclasses = (String [])in.readObject();
	body         = (byte[])in.readObject();
	entrySchemaDigest = (byte[])in.readObject();
	hash	     = in.readLong();
	hashes       = (long[])in.readObject();
	// Flag-day recovery guard: a non-v2 body is refused LOUDLY here (the codec rejects
	// version != 2) -- recovery never silently skips a bad snapshot record.
	if (body != null && body.length == 0
	    && matchAnyRep.className.equals(className))
	{
	    /* The match-any stand-in, logged as the template of a registration
	     * made with a null template. Its body is empty by construction
	     * (makeMatchAny) and is not DER, so it is restored as it was made
	     * and not decoded. MEASURED 2026-12-21 at 1f8bfa4ac (CL-TURNSTILE-0009;
	     * review4-fable probe P5): decoding it failed with "Unexpected end of
	     * DER input", and one notify(null, ...) registration stopped a
	     * persistent space restarting ("Error recovering registrations").
	     * Only this class name is excused: an empty body under any other
	     * class name is still decoded, and still refused.
	     */
	    this.sliceBytes = new byte[0][];
	    this.absent = new boolean[0];
	    this.entryChainCache = null;
	    this.decoded = null;
	} else if (body != null) {
	    EntryV2Codec.Decoded dec = codec().decode(body);
	    this.sliceBytes = dec.sliceBytes;
	    this.absent = dec.absent;
	    // A memoised chain must never outlive the Decoded it was derived from; this
	    // assigns a NEW Decoded, so anything cached against a prior one goes first.
	    this.entryChainCache = null;
	    this.decoded = dec;	// B3 §4.2 slice-reuse source (see the field doc)
	} else {
	    // The retained decode must never outlive the body it was derived from:
	    // a null body here means no validating decode was run, so any decode
	    // this rep might otherwise carry (there is none -- restore() only runs
	    // on a freshly-allocated rep -- but this makes it true by construction)
	    // must not be retained. Likewise the chain memoised from that decode.
	    this.entryChainCache = null;
	    this.decoded = null;
	}
        return this;
    }

    // Utility methods for throwing and logging exceptions
    /** Log and throw a runtime exception */
    private static RuntimeException throwRuntime(RuntimeException e) {
	if (logger.isLoggable(Levels.FAILED)) {
	    logger.log(Levels.FAILED, e.getMessage(), e);
	}

	throw e;
    }

    /** Construct, log, and throw a new MarshalException */
    private static MarshalException throwNewMarshalException(
	    String msg, Exception nested)
	throws MarshalException
    {
	final MarshalException me = new MarshalException(msg, nested);
	if (logger.isLoggable(Levels.FAILED)) {
	    logger.log(Levels.FAILED, msg, me);
	}

	throw me;
    }

    /**
     * Construct, log, and throw a new UnusableEntryException
     */
    private UnusableEntryException throwNewUnusableEntryException(
	    Entry partial, String[] badFields, Throwable[] exceptions)
	throws UnusableEntryException
    {
	final UnusableEntryException uee =
	    new UnusableEntryException(partial, badFields, exceptions);

	if (logger.isLoggable(Levels.FAILED)) {
	    logger.log(Levels.FAILED,
		       message("failure constructing entry of type ", className), uee);
	}

	throw uee;
    }

    /**
     * Construct, log, and throw a new UnusableEntryException, that
     * wraps a given exception.
     */
    private static UnusableEntryException throwNewUnusableEntryException(
            Throwable nested)
	throws UnusableEntryException
    {
	final UnusableEntryException uee = new UnusableEntryException(nested);

	if (logger.isLoggable(Levels.FAILED)) {
	    logger.log(Levels.FAILED, nested.getMessage(), uee);
	}

	throw uee;
    }

    /**
     * Construct, log, and throw a new UnusableEntryException, that
     * will rap a newly constructed UnmarshalException (that optional
     * wraps a given exception).
     */
    private static UnusableEntryException throwNewUnusableEntryException(
            String msg, Exception nested)
	throws UnusableEntryException
    {
	final UnmarshalException ue = new UnmarshalException(msg, nested);
	final UnusableEntryException uee = new UnusableEntryException(ue);

	if (logger.isLoggable(Levels.FAILED)) {
	    logger.log(Levels.FAILED, msg, uee);
	}

	throw uee;
    }
}
