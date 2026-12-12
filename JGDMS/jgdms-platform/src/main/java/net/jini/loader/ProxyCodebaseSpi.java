/*
 * Copyright 2018 The Apache Software Foundation.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package net.jini.loader;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.rmi.server.ExportException;
import java.util.Collection;
import java.util.Iterator;
import net.jini.export.CodebaseAccessor;
import net.jini.io.MarshalledInstance;
import net.jini.io.context.IntegrityEnforcement;

/**
 * A provider used by @{link org.apache.river.api.io.AtomicMarshalInputStream}
 * to allow third party smart proxy's found in a stream to have 
 * {@link net.jini.core.constraint.MethodConstraints} applied by the client
 * to {@link CodebaseAccessor} methods and allow the client to obtain
 * current information about the code base
 * required by the smart proxy {@link MarshalledInstance} and 
 * provide it with a ClassLoader, unique
 * to it's {@link java.lang.reflect.InvocationHandler} instance.
 * 
 * This interface also exists to avoid code base annotation loss when smart 
 * proxy instances are re-serialized, by consulting the original
 * export node, using {@link CodebaseAccessor}.
 * 
 * @see org.apache.river.api.io.AtomicMarshalOutputStream
 * @see org.apache.river.api.io.AtomicMarshalInputStream
 * @see org.apache.river.api.io.AtomicMarshalledInstance
 * 
 * @author peter
 */
public interface ProxyCodebaseSpi {

    /**
     * 
     * @param bootstrapProxy an instance of {@link net.jini.core.constraint.RemoteMethodControl} and
     * {@link net.jini.security.proxytrust.TrustEquivalence}
     * @param serviceProxy marshalled serviceProxy to be deserialized.
     * @param parentLoader default loader of the current stream.
     * @param verifierLoader verifier loader of the current stream.
     * @param context the {@link net.jini.io.ObjectStreamContext} may contain
     * client {@link net.jini.core.constraint.MethodConstraints} to apply to
     * {@link CodebaseAccessor} methods.  The context should also be passed
     * to the {@link MarshalledInstance} get method.
     * @return unmarshalled serviceProxy instance.
     * @throws IOException if an 
     *         <code>IOException</code> occurs while deserializing the
     *         object from its internal representation
     * @throws ClassNotFoundException if any classes necessary
     *         for reconstructing the contained object can not
     *         be found or if context contains integrity constraints
     *		and the integrity of the contained object's codebase
     *		cannot be confirmed.
     */
    public Object resolve(
	    CodebaseAccessor bootstrapProxy,
	    MarshalledInstance serviceProxy,
	    ClassLoader parentLoader,
	    ClassLoader verifierLoader,
	    Collection context) throws IOException, ClassNotFoundException;

    /**
     * As {@link #resolve(CodebaseAccessor, MarshalledInstance, ClassLoader,
     * ClassLoader, Collection)}, for a caller that knows the type the proxy
     * must have.  The implementation must pass {@code type} to the typed
     * {@link MarshalledInstance#get(ClassLoader, boolean, ClassLoader,
     * Collection, Class)}, so that the type bounds the class the marshalled
     * proxy names before that class is constructed, and must return an
     * instance of {@code type} or throw.  The Atomic DER decoder calls only
     * this method.
     *
     * @param <T> the type the caller expects.
     * @param bootstrapProxy as for the untyped method.
     * @param serviceProxy marshalled serviceProxy to be deserialized.
     * @param parentLoader default loader of the current stream.
     * @param verifierLoader verifier loader of the current stream.
     * @param context as for the untyped method.
     * @param type the type the proxy must have, not null.
     * @return unmarshalled serviceProxy instance, an instance of {@code type}.
     * @throws IOException as for the untyped method, or if the unmarshalled
     *         proxy is not an instance of {@code type}.
     * @throws ClassNotFoundException as for the untyped method.
     * @since 4.0
     */
    public <T> T resolve(
	    CodebaseAccessor bootstrapProxy,
	    MarshalledInstance serviceProxy,
	    ClassLoader parentLoader,
	    ClassLoader verifierLoader,
	    Collection context,
	    Class<T> type) throws IOException, ClassNotFoundException;

    /**
     * Used in modular environments when class visibility is expected to
     * be identical at the local and remote endpoints.
     * @param serviceClass the class to check for visibility.
     * @param streamLoader ClassLoader to check class visibility from.
     * @return true if the class should be substituted, false if not.
     */
    public boolean substitute(Class serviceClass, ClassLoader streamLoader);
    
    /**
     * This method does nothing by default, and is optionally implemented,
     * it is called when a service is exported to ensure its ClassLoader
     * is present in the cache in case of a boomerang proxy.
     * 
     * Implementations of this method are not idempotent, calling this method
     * twice for a service will result in an ExportException.
     * 
     * Users generally needn't worry about this method.
     * 
     * @param service local instance of CodebaseAccessor, note that the proxy
     * will not be available via ServiceProxyAccessor as this method is called during export.
     * @param handler to be used for ObjectEndpoint identity.
     * @param loader ClassLoader to use for resolving service implementation classes.
     * @throws java.rmi.server.ExportException if called more than once for a proxy instance.
     * @throws IllegalArgumentException of bootstrapProxy is not a Proxy instance.
     */
    public default void record(CodebaseAccessor service, InvocationHandler handler, ClassLoader loader)
            throws ExportException {}
    
    public static class Util {
	
	/**
	 * Utility method that tests whether to check for Integrity.
	 * 
	 * @param context the object stream context.
	 * @return true if codebase integrity should be verified.
	 */
	public static boolean verifyCodebaseIntegrity(Collection context) {
	    if (context != null){
		Iterator it = context.iterator();
		while (it.hasNext()){
		    Object next = it.next();
		    if (next instanceof IntegrityEnforcement){
			return ((IntegrityEnforcement) next).integrityEnforced();
		    }
		}
	    }
	    return false;
	}
    }
    
}
