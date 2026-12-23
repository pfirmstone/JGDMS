/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.apache.river.api.net;

import org.apache.river.action.GetPropertyAction;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.ObjectStreamException;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.JarURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandlerFactory;
import java.nio.ByteBuffer;
import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.CodeSource;
import java.security.Permission;
import java.security.Principal;
import java.security.PrivilegedAction;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.river.api.io.Replace;

import org.apache.river.impl.Messages;

/**
 * This class loader is responsible for loading classes and resources from a
 * list of URLs which can refer to either directories or JAR files. Classes
 * loaded by this {@code URLClassLoader} are granted permission to access the
 * URLs contained in the URL search list.
 * <p>
 * Unlike java.net.URLClassLoader, {@link CodeSource#equals(java.lang.Object) } 
 * and {@link CodeSource#hashCode() } is based on Certificate
 * and RFC3986 {@link Uri#equals(java.lang.Object) } and {@link Uri#hashCode() }, 
 * not {@link URL#equals(java.lang.Object)}. SecureClassLoader
 * uses the overridden CodeSource equality as a key to cache ProtectionDomain's.
 * <p>
 * The following property 
 * <code>-Dnet.jini.loader.codebaseAnnotation=URL</code> 
 * may be set from the command line to revert to {@link URL#equals(java.lang.Object) }
 * and {@link URL#hashCode() }.
 * <p>
 * This allows implementors of {@link java.rmi.Remote} to do two things:
 * <ol>
 * <li>Utilise replication of codebase servers or mirrors.</li>
 * <li>Use different domain names to ensure separation of proxy classes that 
 * otherwise utilise identical jar files</li>
 * </ol>
 * <p>
 * The locking strategy of this ClassLoader is by default, the standard 
 * ClassLoader strategy.  This ClassLoader is also thread safe, so can use
 * a Parallel loading / synchronization strategy if the platform supports it.
 * <p>
 * @since 3.0.0
 */
public class RFC3986URLClassLoader extends java.net.URLClassLoader {
    
    /**
     * value of "net.jini.loader.codebaseAnnotation" property, as cached at class
     * initialization time.  It may contain malformed URLs.
     */
    private final static boolean uri;
    
    private final static Logger logger = Logger.getLogger(RFC3986URLClassLoader.class.getName());

    /**
     * DirtyChai {@code SecureClassLoader.defineClass(String, byte[], int, int,
     * CodeSource, Principal[])} overload, resolved via reflection at class
     * initialisation time.  {@code null} on a standard JDK where the overload
     * does not exist — all callers must treat {@code null} as "not available".
     * The method is {@code protected} in DirtyChai so no {@code setAccessible}
     * call is required; the probe simply checks for its presence.
     */
    private static final Method DIRTY_CHAI_DEFINE_BYTES;

    /**
     * DirtyChai {@code SecureClassLoader.defineClass(String, ByteBuffer,
     * CodeSource, Principal[])} overload, resolved via reflection at class
     * initialisation time.  {@code null} on a standard JDK.
     */
    static final Method DIRTY_CHAI_DEFINE_BUFFER;

    static {
        try {
            registerAsParallelCapable();//Since 1.7
        } catch (NoSuchMethodError e){
	    // Ignore, earlier version of Java.
            logger.log(Level.FINEST, "Platform doesn't support parallel class loading", e);
	}        
        String codebaseAnnotationProperty = null;
	String prop = AccessController.doPrivileged(
           new GetPropertyAction("net.jini.loader.codebaseAnnotation"));
	if (prop != null && prop.trim().length() > 0) codebaseAnnotationProperty = prop;
        uri = codebaseAnnotationProperty == null || 
            !Uri.asciiStringsUpperCaseEqual(codebaseAnnotationProperty, "URL");

        // Probe for DirtyChai Principal-aware defineClass overloads.
        // The methods are protected in DirtyChai's SecureClassLoader, so no
        // setAccessible call is required — the probe simply checks for presence.
        // On a standard JDK these methods do not exist and the lookups return
        // null; all callers treat null as "fall back to the standard path".
        Method defBytes = null;
        Method defBuffer = null;
        try {
            defBytes = java.security.SecureClassLoader.class.getDeclaredMethod(
                    "defineClass",
                    String.class, byte[].class, int.class, int.class,
                    CodeSource.class, Principal[].class);
        } catch (NoSuchMethodException ignored) {
            // Standard JDK — DirtyChai overload not present.
        }
        try {
            defBuffer = java.security.SecureClassLoader.class.getDeclaredMethod(
                    "defineClass",
                    String.class, ByteBuffer.class,
                    CodeSource.class, Principal[].class);
        } catch (NoSuchMethodException ignored) {
            // Standard JDK — DirtyChai overload not present.
        }
        DIRTY_CHAI_DEFINE_BYTES = defBytes;
        DIRTY_CHAI_DEFINE_BUFFER = defBuffer;
    }
    
    /**
     * Why an element of the search path could not be opened, or {@code null}
     * while every element tried so far either opened or is not there.  The
     * element is not tried again (nor is a jar in the file system that an index
     * names, see {@link #failedJars}), so from then on a class it holds cannot
     * be told from a class that does not exist, except by this cause.  An
     * element whose opening was refused or failed in another way is remembered
     * here too, and so is a jar whose {@code Class-Path} or index could not be
     * read: the jars it names are not searched.
     * <p>
     * The cause stays when a jar fetched over the network opens at a later
     * try.  There is one field for every element, the last failure in it, so
     * clearing it could lose the cause of another element that is still unread.
     */
    private volatile IOException unopenedElement;

    /**
     * The jars whose opening failed, as the search path or an index names
     * them; a jar that is simply not there is not listed.  A jar of the search
     * path leaves the search list when it is first tried, so it is never tried
     * again; a jar in the file system that an index names is looked up here for
     * the same effect.  One fetched over the network is tried again although it
     * is listed: a server error may pass, and must not hide the jar for the
     * life of the loader.  {@link #unopenedElement} is set before a jar is
     * added, so a lookup that skips it has its cause to give.
     */
    private final Set<String> failedJars =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private final List<URL> originalUrls; // Copy on Write

    private final List<URL> searchList; // Synchronized
    
    /* synchronize on handlerList for all access to handlerList and handlerMap */
    private final List<URLHandler> handlerList;
    private final Map<Uri, URLHandler> handlerMap = new HashMap<Uri, URLHandler>();

    private final URLStreamHandlerFactory factory;

    private final AccessControlContext creationContext;

    /**
     * Server SPIFFE (or other workload) principals to embed in every
     * {@link java.security.ProtectionDomain} created by this loader when
     * running on a DirtyChai JDK.  Cloned from the constructor argument;
     * {@code null} on standard deployments or when no principals are known.
     */
    private final Principal[] serverPrincipals;

    private static class SubURLClassLoader extends RFC3986URLClassLoader {
        // The subclass that overwrites the loadClass() method

        SubURLClassLoader(URL[] urls, AccessControlContext context) {
            super(urls, ClassLoader.getSystemClassLoader(), null, context);
        }

        SubURLClassLoader(URL[] urls, ClassLoader parent, AccessControlContext context) {
            super(urls, parent, null, context);
        }

        /**
         * Overrides the {@code loadClass()} of {@code ClassLoader}. It calls
         * the security manager's {@code checkPackageAccess()} before
         * attempting to load the class.
         *
         * @return the Class object.
         * @param className
         *            String the name of the class to search for.
         * @param resolveClass
         *            boolean indicates if class should be resolved after
         *            loading.
         * @throws ClassNotFoundException
         *             If the class could not be found.
         */
        @Override
        protected Class<?> loadClass(String className, boolean resolveClass) 
                throws ClassNotFoundException 
        {
            /* Synchronization or locking isn't necessary here, ClassLoader
             * has it's own locking scheme, which is likely to change depending
             * on concurrency or multi thread strategies.
             */ 
            SecurityManager sm = System.getSecurityManager();
            if (sm != null) {
                int index = className.lastIndexOf('.');
                if (index != -1) { // skip if class is from a default package
                        sm.checkPackageAccess(className.substring(0, index));
                }
            }
            return super.loadClass(className, resolveClass);
        }
    }

    private static class IndexFile {

        private final HashMap<String, List<URL>> map;
        //private URLClassLoader host;


        /**
         * @return the index, or {@code null} if the entry names no jar
         * @throws IOException if the entry cannot be read or names something
         *         that is no URL: the jars it sends packages to are then unknown
         */
        static IndexFile readIndexFile(JarFile jf, JarEntry indexEntry, URL url) throws IOException {
            BufferedReader in = null;
            InputStream is = null;
            try {
                // Add mappings from resource to jar file
                String parentURLString = getParentURL(url).toExternalForm();
                String prefix = new StringBuilder("jar:") //$NON-NLS-1$
                        .append(parentURLString).append("/").toString(); //$NON-NLS-1$
                is = jf.getInputStream(indexEntry);
                in = new BufferedReader(new InputStreamReader(is, "UTF8"));
                HashMap<String, List<URL>> pre_map = new HashMap<String, List<URL>>();
                // Ignore the 2 first lines (index version)
                if (in.readLine() == null) return null;
                if (in.readLine() == null) return null;
                TOP_CYCLE:
                while (true) {
                    String line = in.readLine();
                    if (line == null) {
                        break;
                    }
                    URL jar = new URL(new StringBuilder().append(prefix).append(line).append("!/").toString()); //$NON-NLS-1$
                    while (true) {
                        line = in.readLine();
                        if (line == null) {
                            break TOP_CYCLE;
                        }
                        if ("".equals(line)) {
                            break;
                        }
                        List<URL> list;
                        if (pre_map.containsKey(line)) {
                            list = pre_map.get(line);
                        } else {
                            list = new LinkedList<URL>();
                            pre_map.put(line, list);
                        }
                        list.add(jar);
                    }
                }
                if (!pre_map.isEmpty()) {
                    return new IndexFile(pre_map);
                }
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (IOException e) {
                    }
                }
                if (is != null) {
                    try {
                        is.close();
                    } catch (IOException e) {
                    }
                }
            }
            return null;
        }

        private static URL getParentURL(URL url) throws IOException {
            URL fileURL = ((JarURLConnection) url.openConnection()).getJarFileURL();
            String file = fileURL.getFile();
            String parentFile = new File(file).getParent();
            parentFile = parentFile.replace(File.separatorChar, '/');
            if (parentFile.charAt(0) != '/') {
                parentFile = new StringBuilder("/").append(parentFile).toString(); //$NON-NLS-1$
            }
            URL parentURL = new URL(fileURL.getProtocol(), fileURL
                    .getHost(), fileURL.getPort(), parentFile);
            return parentURL;
        }

        public IndexFile(HashMap<String,List<URL>> map) {
            // Don't need to defensively copy map, it's created for and only
            // used here.
            this.map = map;
        }

        List<URL> get(String name) {
            synchronized (map){
                return map.get(name);
            }
        }
    }

    private static class URLHandler {
        final URL url;
        final URL codeSourceUrl;
        final RFC3986URLClassLoader loader;

        public URLHandler(URL url, RFC3986URLClassLoader loader) {
            this.url = url;
            this.codeSourceUrl = url;
            this.loader = loader;
        }
        
        public URLHandler(URL url, URL codeSourceUrl, RFC3986URLClassLoader loader){
            this.url = url;
            this.codeSourceUrl = codeSourceUrl;
            this.loader = loader;
        }

        void findResources(String name, List<URL> resources) {
            URL res = findResource(name);
            if (res != null && !resources.contains(res)) {
                resources.add(res);
            }
        }

        Class<?> findClass(String packageName, String name, String origName) {
            URL resURL = targetURL(url, name);
            if (resURL != null) {
                try {
                    InputStream is = resURL.openStream();
                    return createClass(is, packageName, origName);
                } catch (IOException e) {
                    if (!meansNotThere(e)) {
                        throw new UnreadableClassException(e);
                    }
                }
            }
            return null;
        }


        Class<?> createClass(InputStream is, String packageName, String origName) {
            if (is == null) {
                return null;
            }
            byte[] clBuf = null;
            try {
                clBuf = getBytes(is);
            } catch (IOException e) {
                throw new UnreadableClassException(e);
            } finally {
                try {
                    is.close();
                } catch (IOException e) {
                }
            }
            if (packageName != null) {
                String packageDotName = packageName.replace('/', '.');
                Package packageObj = loader.getPackage(packageDotName);
                if (packageObj == null) {
                    try {
                        loader.definePackage(packageDotName, null, null,
                                            null, null, null, null, null);
                    } catch (IllegalArgumentException e){
                        // Already exists, this is in case of concurrent access
                        // which is very unlikely.
                        packageObj = loader.getPackage(packageDotName);
                        if (packageObj.isSealed()) {
                            throw new SecurityException(Messages
                                    .getString("luni.A1")); //$NON-NLS-1$
                        }
                    }
                } else {
                    if (packageObj.isSealed()) {
                        throw new SecurityException(Messages
                                .getString("luni.A1")); //$NON-NLS-1$
                    }
                }
            }
            // The package is defined and isn't sealed, safe to define class.
            CodeSource cs = uri
                    ? new UriCodeSource(codeSourceUrl, (Certificate[]) null, null)
                    : new CodeSource(codeSourceUrl, (Certificate[]) null);
            return loader.defineClassWithPrincipals(origName, clBuf, 0,
                    clBuf != null ? clBuf.length : 0, cs);
        }

        URL findResource(String name) {
            URL resURL = targetURL(url, name);
            if (resURL != null) {
                try {
                    URLConnection uc = resURL.openConnection();
                    uc.getInputStream().close();
                    // HTTP can return a stream on a non-existent file
                    // So check for the return code;
                    if (!resURL.getProtocol().equals("http")) { //$NON-NLS-1$
                        return resURL;
                    }
                    int code;
                    if ((code = ((HttpURLConnection) uc).getResponseCode()) >= 200
                            && code < 300) {
                        return resURL;
                    }
                } catch (SecurityException e) {
                    return null;
                } catch (IOException e) {
                    return null;
                }
            }
            return null;
        }

        URL targetURL(URL base, String name) {
            try {
                String file = new StringBuilder().append(base.getFile()).append(URIEncoderDecoder.quoteIllegal(name,
                        new StringBuilder("/@").append(Uri.someLegal).toString())).toString();

                return new URL(base.getProtocol(), base.getHost(), base.getPort(),
                        file, null);
            } catch (UnsupportedEncodingException e) {
                return null;
            } catch (MalformedURLException e) {
                return null;
            }
        }
        
        public void close() throws IOException {
            // do nothing.
        }

    }

    private static class URLJarHandler extends URLHandler {
        private final JarFile jf;
        private final String prefixName;
        private final IndexFile index;
        private final Map<Uri, URLHandler> subHandlers = new HashMap<Uri, URLHandler>();

        public URLJarHandler(URL url, URL jarURL, JarFile jf, String prefixName, RFC3986URLClassLoader loader) {
            super(url, jarURL, loader);
            this.jf = jf;
            this.prefixName = prefixName;
            final JarEntry je = jf.getJarEntry("META-INF/INDEX.LIST"); //$NON-NLS-1$
            IndexFile read = null;
            if (je != null && loader.followsEmbeddedJarReferences()) {
                try {
                    read = IndexFile.readIndexFile(jf, je, url);
                } catch (IOException e) {
                    loader.referencesUnread(url, e);
                }
            }
            this.index = read;
        }

        public URLJarHandler(URL url, URL jarURL, JarFile jf, String prefixName, IndexFile index, RFC3986URLClassLoader loader) {
            super(url, jarURL, loader);
            this.jf = jf;
            this.prefixName = prefixName;
            this.index = index;
        }

        IndexFile getIndex() {
            return index;
        }

        @Override
        void findResources(String name, List<URL> resources) {
            URL res = findResourceInOwn(name);
            if (res != null && !resources.contains(res)) {
                resources.add(res);
            }
            if (index != null) {
                int pos = name.lastIndexOf("/"); //$NON-NLS-1$
                // only keep the directory part of the resource
                // as index.list only keeps track of directories and root files
                String indexedName = (pos > 0) ? name.substring(0, pos) : name;
                List<URL> urls = index.get(indexedName);
                if (urls != null) {
                    synchronized (urls){
                        urls.remove(url);
                        urls = new ArrayList<URL>(urls); // Defensive copy to avoid sync
                    }
                    for (URL u : urls) {
                        URLHandler h = getSubHandler(u);
                        if (h != null) {
                            h.findResources(name, resources);
                        }
                    }
                }
            }

        }

        @Override
        Class<?> findClass(String packageName, String name, String origName) {
            String entryName = new StringBuilder(prefixName.length() + name.length()).append(prefixName).append(name).toString();
            JarEntry entry = jf.getJarEntry(entryName);
            // Only the entry of exactly this name is the class.  getJarEntry
            // also answers "p/C.class" with a directory entry "p/C.class/" when
            // the jar has no entry of the exact name, and that entry's stream
            // gives whatever data it holds.  A class file stored there was
            // defined, although a reader that takes the names ending in
            // ".class" for the jar's classes (the bytecode analysis behind a
            // codebase verdict) never saw it (Fable review 2026-12-23; measured,
            // CodebaseVerificationResolveTest in jgdms-pref-class-loader).
            UnreadableClassException unread = null;
            if (entry != null && entryName.equals(entry.getName())) {
                /**
                 * Avoid recursive load class, especially the class
                 * is an implementation class of security provider
                 * and the jar is signed.
                 */
                try {
                    Manifest manifest = jf.getManifest();
                    return createClass(entry, manifest, packageName, origName);
                } catch (IOException e) {
                    // The jar has the class and it could not be read: the
                    // index is still tried, then the failure is reported.
                    unread = new UnreadableClassException(e);
                }
            }
            if (index != null) {
                List<URL> urls;
                if (packageName == null) {
                    urls = index.get(name);
                } else {
                    urls = index.get(packageName);
                }
                if (urls != null) {
                    synchronized (urls){
                        urls.remove(url);
                        urls = new ArrayList<URL>(urls); // Defensive copy.
                    }
                    for (URL u : urls) {
                        URLHandler h = getSubHandler(u);
                        if (h != null) {
                            try {
                                Class<?> res = h.findClass(packageName, name, origName);
                                if (res != null) {
                                    return res;
                                }
                            } catch (UnreadableClassException e) {
                                // A later jar of the index may still have the class.
                                if (unread == null) {
                                    unread = e;
                                }
                            }
                        }
                    }
                }
            }
            if (unread != null) {
                throw unread;
            }
            return null;
        }

        private Class<?> createClass(JarEntry entry, Manifest manifest, String packageName, String origName)
                throws IOException {
            InputStream is = null;
            byte[] clBuf;
            try {
                is = jf.getInputStream(entry);
                clBuf = getBytes(is);
            } finally {
                if (is != null) {
                    try {
                        is.close();
                    } catch (IOException e) {
                    }
                }
            }
            if (packageName != null) {
                String packageDotName = packageName.replace('/', '.');
                Package packageObj = loader.getPackage(packageDotName);
                if (packageObj == null) {
                    if (manifest != null) {
                        loader.definePackage(packageDotName, manifest,
                                codeSourceUrl);
                    } else {
                        loader.definePackage(packageDotName, null, null,
                                null, null, null, null, null);
                    }
                } else {
                    boolean exception = packageObj.isSealed();
                    if (manifest != null) {
                        if (loader.isSealed(manifest, new StringBuilder().append(packageName).append("/").toString())) {
                            exception = !packageObj
                                    .isSealed(codeSourceUrl);
                        }
                    }
                    if (exception) {
                        throw new SecurityException(Messages
                                .getString("luni.A1", packageName)); //$NON-NLS-1$
                    }
                }
            }
            CodeSource codeS = uri ? 
                new UriCodeSource(codeSourceUrl, entry.getCertificates(),null) 
                : new CodeSource(codeSourceUrl, entry.getCertificates());
            return loader.defineClassWithPrincipals(origName, clBuf, 0,
                    clBuf.length, codeS);
        }

        URL findResourceInOwn(String name) {
            String entryName = new StringBuilder(prefixName.length() + name.length()).append(prefixName).append(name).toString();
            if (jf.getEntry(entryName) != null) {
                return targetURL(url, name);
            }
            return null;
        }

        @Override
        URL findResource(String name) {
            URL res = findResourceInOwn(name);
            if (res != null) {
                return res;
            }
            if (index != null) {
                int pos = name.lastIndexOf("/"); //$NON-NLS-1$
                // only keep the directory part of the resource
                // as index.list only keeps track of directories and root files
                String indexedName = (pos > 0) ? name.substring(0, pos) : name;
                List<URL> urls = index.get(indexedName);
                if (urls != null) {
                    synchronized (urls){
                        urls.remove(url);
                        urls = new ArrayList<URL>(urls); // Defensive copy.
                    }
                    for (URL u : urls) {
                        URLHandler h = getSubHandler(u);
                        if (h != null) {
                            res = h.findResource(name);
                            if (res != null) {
                                return res;
                            }
                        }
                    }
                }
            }
            return null;
        }

        private URLHandler getSubHandler(URL url) {
            Uri key = null;
            try {
                key = Uri.urlToUri(url);
            } catch (URISyntaxException ex) {
                logger.log(Level.WARNING, new StringBuilder("Unable to create Uri from URL").append(url.toString()).toString(), ex);
            }
            synchronized (subHandlers){
                URLHandler sub = subHandlers.get(key);
                if (sub != null) {
                    return sub;
                }
                // A jar in the file system whose opening failed is not tried
                // again (see failedJars).  url is a jar: URL, so its file part
                // is the URL of the jar, scheme first.
                if (url.getFile().startsWith("file:") //$NON-NLS-1$
                        && loader.failedJars.contains(url.toExternalForm())) {
                    return null;
                }
                String protocol = url.getProtocol();
                if (protocol.equals("jar")) { //$NON-NLS-1$
                    sub = loader.createURLJarHandler(url);
                } else if (protocol.equals("file")) { //$NON-NLS-1$
                    sub = createURLSubJarHandler(url);
                } else {
                    sub = loader.createURLHandler(url);
                }
                if (sub != null && key != null) {
                    subHandlers.put(key, sub);
                }
                return sub;
            }
        }

        private URLHandler createURLSubJarHandler(URL url) {
            String prfixName;
            String file = url.getFile();
            if (url.getFile().endsWith("!/")) { //$NON-NLS-1$
                prfixName = "";
            } else {
                int sepIdx = file.lastIndexOf("!/"); //$NON-NLS-1$
                if (sepIdx == -1) {
                    // Invalid URL, don't look here again
                    return null;
                }
                sepIdx += 2;
                prfixName = file.substring(sepIdx);
            }
            URL jarURL = null;
            try {
                jarURL = ((JarURLConnection) url
                        .openConnection()).getJarFileURL();
                JarFile jfile = loader.openJarFile(jarURL);
                URLJarHandler jarH = new URLJarHandler(url, jarURL, jfile, prfixName, loader);
                // TODO : to think what we should do with indexes & manifest.class file here
                return jarH;
            } catch (IOException e) {
                loader.couldNotOpen(url, jarURL, e);
            } catch (RuntimeException e) {
                throw loader.failedToOpen(url, e);
            }
            return null;
        }
        
        public void close() throws IOException {
            IOException first = null;
            try {
                jf.close();
            } catch (IOException e){
                first = e;
            }
            synchronized (subHandlers){
                Iterator<URLHandler> it = subHandlers.values().iterator();
                while (it.hasNext()){
                    try {
                        it.next().close();
                    } catch (IOException e){
                        if (first == null) first = e;
                        else {
                            logger.log(Level.WARNING, "Unable to close URLHandler during URLClassLoader close()", e);
                        }
                    }
                }
                subHandlers.clear();
            }
            if (first != null) throw first;
        }

    }

    private static class URLFileHandler extends URLHandler {
        private final String prefix;

        public URLFileHandler(URL url, RFC3986URLClassLoader loader) {
            super(url, loader);
            String baseFile = url.getFile();
            String host = url.getHost();
            int hostLength = 0;
            if (host != null) {
                hostLength = host.length();
            }
            StringBuilder buf = new StringBuilder(2 + hostLength
                    + baseFile.length());
            if (hostLength > 0) {
                buf.append("//").append(host); //$NON-NLS-1$
            }
            // baseFile always ends with '/'
            buf.append(baseFile);
            prefix = buf.toString();
        }

        /**
         * The directory as a file name: the {@code %XX} escapes of the URL
         * decoded and a {@code +} kept, as {@link #isFileThatIsThere} reads a
         * jar's.  {@code java.net.URLDecoder}, for form data, turns it into a
         * space, so a directory with a {@code +} in its path gave nothing.
         *
         * @throws IllegalArgumentException if a {@code %} starts no escape
         */
        private String directory() throws UnsupportedEncodingException {
            return URIEncoderDecoder.decode(prefix);
        }

        @Override
        Class<?> findClass(String packageName, String name, String origName) {
            String filename;
            try {
                // the class name is no part of the URL and is not decoded
                filename = new StringBuilder(directory()).append(name).toString();
            } catch (IllegalArgumentException e) {
                return null;
            } catch (UnsupportedEncodingException e) {
                return null;
            }

            File file = new File(filename);
            if (file.exists()) {
		InputStream is = null;
                try {
                    is = new FileInputStream(file);
                    return createClass(is, packageName, origName);
                } catch (FileNotFoundException e) {
                    // A file that is there and will not open is not an absent class.
                    if (file.isFile()) {
                        throw new UnreadableClassException(e);
                    }
                } finally {
		    try {
			if (is != null) is.close();
		    } catch (IOException ex){}//Ignore
		}
            }
            return null;
        }

        @Override
        URL findResource(String name) {
            int idx = 0;
            String filename;

            // Do not create a UNC path, i.e. \\host
            while (idx < name.length() && 
                   ((name.charAt(idx) == '/') || (name.charAt(idx) == '\\'))) {
                idx++;
            }

            if (idx > 0) {
                name = name.substring(idx);
            }

            try {
                filename = new StringBuilder(directory()).append(name).toString();

                if (new File(filename).exists()) {
                    return targetURL(url, name);
                }
                return null;
            } catch (IllegalArgumentException e) {
                return null;
            } catch (UnsupportedEncodingException e) {
                // must not happen
                throw new AssertionError(e);
            }
        }

    }
    
    /**
     * To avoid CodeSource equals and hashCode methods in SecureClassLoader keys.
     * 
     * CodeSource uses DNS lookup calls to check location IP addresses are 
     * equal.
     * 
     * This class must not be serialized.
     */
    private static class UriCodeSource extends CodeSource implements Replace {
        private static final long serialVersionUID = 1L;
        private final Uri uri;
        private final int hashCode;
        
        UriCodeSource(URL url, Certificate [] certs, Collection<Permission> perms){
            super(url, certs);
            Uri uRi = null;
            try {
                uRi = Uri.urlToUri(url);
            } catch (URISyntaxException ex) { }//Ignore
            this.uri = uRi;
            int hash = 7;
            hash = 23 * hash + (this.uri != null ? this.uri.hashCode() : 0);
            hash = 23 * hash + (certs != null ? Arrays.hashCode(certs) : 0);
            hashCode = hash;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
        
        @Override
        public boolean equals(Object o){
            if (!(o instanceof UriCodeSource)) return false;
            if (uri == null) return super.equals(o);
            UriCodeSource that = (UriCodeSource) o;
            if ( !uri.equals(that.uri)) return false;
            Certificate [] mine = getCertificates();
            Certificate [] theirs = that.getCertificates();
            if ( mine == null && theirs == null) return true;
            if ( mine == null && theirs != null) return false;
            if ( mine != null && theirs == null) return false;
            return (Arrays.asList(getCertificates()).equals(
                    Arrays.asList(that.getCertificates())));
        }
        
        @Override
        public Object writeReplace() throws ObjectStreamException {
            return new CodeSource(getLocation(), getCertificates());
        }
       
    }


    /**
     * Constructs a new {@code URLClassLoader} instance. The newly created
     * instance will have the system ClassLoader as its parent. URLs that end
     * with "/" are assumed to be directories, otherwise they are assumed to be
     * JAR files.
     *
     * @param urls
     *            the list of URLs where a specific class or file could be
     *            found.
     * @throws SecurityException
     *             if a security manager exists and its {@code
     *             checkCreateClassLoader()} method doesn't allow creation of
     *             new ClassLoaders.
     */
    public RFC3986URLClassLoader(URL[] urls) {
        this(urls, ClassLoader.getSystemClassLoader(), null);
    }

    /**
     * Constructs a new URLClassLoader instance. The newly created instance will
     * have the system ClassLoader as its parent. URLs that end with "/" are
     * assumed to be directories, otherwise they are assumed to be JAR files.
     * 
     * @param urls
     *            the list of URLs where a specific class or file could be
     *            found.
     * @param parent
     *            the class loader to assign as this loader's parent.
     * @throws SecurityException
     *             if a security manager exists and its {@code
     *             checkCreateClassLoader()} method doesn't allow creation of
     *             new class loaders.
     */
    public RFC3986URLClassLoader(URL[] urls, ClassLoader parent) {
        this(urls, parent, null);
    }

    /**
     * Adds the specified URL to the search list.
     *
     * @param url
     *            the URL which is to add.
     */
    @Override
    protected void addURL(URL url) {
        try {
            originalUrls.add(url);
            searchList.add(createSearchURL(url));
        } catch (MalformedURLException e) {
        }
    }

    /**
     * Returns all known URLs which point to the specified resource.
     *
     * @param name
     *            the name of the requested resource.
     * @return the enumeration of URLs which point to the specified resource.
     * @throws IOException
     *             if an I/O error occurs while attempting to connect.
     */
    @Override
    public Enumeration<URL> findResources(final String name) throws IOException {
        List<URL> result = AccessController.doPrivileged(
                new PrivilegedAction<List<URL>>() {
                    @Override
                    public List<URL> run() {
                        List<URL> results = new LinkedList<URL>();
                        findResourcesImpl(name, results);
                        return results;
                    }
                }, creationContext);
        SecurityManager sm;
        int length = result.size();
        if (length > 0 && (sm = System.getSecurityManager()) != null) {
            ArrayList<URL> reduced = new ArrayList<URL>(length);
            for (int i = 0; i < length; i++) {
                URL url = result.get(i);
                try {
                    sm.checkPermission(url.openConnection().getPermission());
                    reduced.add(url);
                } catch (IOException e) {
                } catch (SecurityException e) {
                }
            }
            result = reduced;
        }
        return Collections.enumeration(result);
    }

    void findResourcesImpl(String name, List<URL> result) {
        if (name == null) {
            return;
        }
        int n = 0;
        while (true) {
            URLHandler handler = getHandler(n++);
            if (handler == null) {
                break;
            }
            handler.findResources(name, result);
        }
    }


    /**
     * Converts an input stream into a byte array.
     *
     * @param is
     *            the input stream
     * @return byte[] the byte array
     */
    private static byte[] getBytes(InputStream is)
            throws IOException {
        byte[] buf = new byte[4096];
        ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
        int count;
        while ((count = is.read(buf)) > 0) {
            bos.write(buf, 0, count);
        }
        return bos.toByteArray();
    }

    /**
     * Gets all permissions for the specified {@code codesource}. First, this
     * method retrieves the permissions from the system policy. If the protocol
     * is "file:/" then a new permission, {@code FilePermission}, granting the
     * read permission to the file is added to the permission collection.
     * Otherwise, connecting to and accepting connections from the URL is
     * granted.
     *
     * @param codesource
     *            the code source object whose permissions have to be known.
     * @return the list of permissions according to the code source object.
     */
//    @Override
//    protected PermissionCollection getPermissions(final CodeSource codesource) {
//        PermissionCollection pc = super.getPermissions(codesource);
//        URL u = codesource.getLocation();
//        if (u.getProtocol().equals("jar")) { //$NON-NLS-1$
//            try {
//                // Create a URL for the resource the jar refers to
//                u = ((JarURLConnection) u.openConnection()).getJarFileURL();
//            } catch (IOException e) {
//                // This should never occur. If it does continue using the jar
//                // URL
//            }
//        }
//        if (u.getProtocol().equals("file")) { //$NON-NLS-1$
//            String path = u.getFile();
//            String host = u.getHost();
//            if (host != null && host.length() > 0) {
//                path = "//" + host + path; //$NON-NLS-1$
//            }
//
//            if (File.separatorChar != '/') {
//                path = path.replace('/', File.separatorChar);
//            }
//            if (isDirectory(u)) {
//                pc.add(new FilePermission(path + "-", "read")); //$NON-NLS-1$ //$NON-NLS-2$
//            } else {
//                pc.add(new FilePermission(path, "read")); //$NON-NLS-1$
//            }
//        } else {
//            String host = u.getHost();
//            if (host.length() == 0) {
//                host = "localhost"; //$NON-NLS-1$
//            }
//            pc.add(new SocketPermission(host, "connect, accept")); //$NON-NLS-1$
//        }
//        return pc;
//    }

    /**
     * Returns the search list of this {@code URLClassLoader}.
     *
     * @return the list of all known URLs of this instance.
     */
    @Override
    public URL[] getURLs() {
        return originalUrls.toArray(new URL[originalUrls.size()]);
    }

    /**
     * Determines if the URL is pointing to a directory.
     */
    private static boolean isDirectory(URL url) {
        String file = url.getFile();
        return (file.length() > 0 && file.charAt(file.length() - 1) == '/');
    }

    /**
     * Returns a new {@code URLClassLoader} instance for the given URLs and the
     * system {@code ClassLoader} as its parent. The method {@code loadClass()}
     * of the new instance will call {@code
     * SecurityManager.checkPackageAccess()} before loading a class.
     *
     * @param urls
     *            the list of URLs that is passed to the new {@code
     *            URLClassloader}.
     * @return the created {@code URLClassLoader} instance.
     */
    public static URLClassLoader newInstance(final URL[] urls) {
        final AccessControlContext context = AccessController.getContext();
        RFC3986URLClassLoader sub = AccessController
                .doPrivileged(new PrivilegedAction<RFC3986URLClassLoader>() {
                    @Override
                    public RFC3986URLClassLoader run() {
                        return new SubURLClassLoader(urls, context);
                    }
                });
        return sub;
    }

    /**
     * Returns a new {@code URLClassLoader} instance for the given URLs and the
     * specified {@code ClassLoader} as its parent. The method {@code
     * loadClass()} of the new instance will call the SecurityManager's {@code
     * checkPackageAccess()} before loading a class.
     *
     * @param urls
     *            the list of URLs that is passed to the new URLClassloader.
     * @param parentCl
     *            the parent class loader that is passed to the new
     *            URLClassloader.
     * @return the created {@code URLClassLoader} instance.
     */
    public static URLClassLoader newInstance(final URL[] urls,
                                             final ClassLoader parentCl) {
        final AccessControlContext context = AccessController.getContext();
        RFC3986URLClassLoader sub = AccessController
                .doPrivileged(new PrivilegedAction<RFC3986URLClassLoader>() {
                    @Override
                    public RFC3986URLClassLoader run() {
                        return new SubURLClassLoader(urls, parentCl, context);
                    }
                });
        return sub;
    }

    /**
     * Constructs a new {@code URLClassLoader} instance. The newly created
     * instance will have the specified {@code ClassLoader} as its parent and
     * use the specified factory to create stream handlers. URLs that end with
     * "/" are assumed to be directories, otherwise they are assumed to be JAR
     * files.
     * 
     * @param searchUrls
     *            the list of URLs where a specific class or file could be
     *            found.
     * @param parent
     *            the {@code ClassLoader} to assign as this loader's parent.
     * @param factory
     *            the factory that will be used to create protocol-specific
     *            stream handlers.
     * @throws SecurityException
     *             if a security manager exists and its {@code
     *             checkCreateClassLoader()} method doesn't allow creation of
     *             new {@code ClassLoader}s.
     */
    public RFC3986URLClassLoader(URL[] searchUrls, ClassLoader parent,
                          URLStreamHandlerFactory factory) {
        this(searchUrls, parent, factory, AccessController.getContext());
    }
    
    /**
     * Constructs a new {@code URLClassLoader} instance.The newly created
     * instance will have the specified {@code ClassLoader} as its parent and
     * use the specified factory to create stream handlers. URLs that end with
     * "/" are assumed to be directories, otherwise they are assumed to be JAR
     * files.
     * 
     * @param searchUrls
     *            the list of URLs where a specific class or file could be
     *            found.
     * @param parent
     *            the {@code ClassLoader} to assign as this loader's parent.
     * @param factory
     *            the factory that will be used to create protocol-specific
     *            stream handlers.
     * @param context the context used to find classes and resources, if null
     *            the callers context will be used.
     * @throws SecurityException
     *             if a security manager exists and its {@code
     *             checkCreateClassLoader()} method doesn't allow creation of
     *             new {@code ClassLoader}s.
     */
    public RFC3986URLClassLoader( URL[] searchUrls, 
                            ClassLoader parent, 
                            URLStreamHandlerFactory factory, 
                            AccessControlContext context)
    {
        this(searchUrls, parent, factory, context, null);
    }

    /**
     * Constructs a new {@code URLClassLoader} instance.The newly created
     * instance will have the specified {@code ClassLoader} as its parent and
     * use the specified factory to create stream handlers. URLs that end with
     * "/" are assumed to be directories, otherwise they are assumed to be JAR
     * files.
     * <p>
     * The {@code serverPrincipals} parameter specifies the peer/server's
     * workload principals (e.g. SPIFFE principals) to embed in every
     * {@link java.security.ProtectionDomain} created by this loader when
     * running on a DirtyChai JDK.  The array is cloned immediately and stored
     * in a final field; it is safe to pass a shared array.
     *
     * @param searchUrls
     *            the list of URLs where a specific class or file could be
     *            found.
     * @param parent
     *            the {@code ClassLoader} to assign as this loader's parent.
     * @param factory
     *            the factory that will be used to create protocol-specific
     *            stream handlers.
     * @param context the context used to find classes and resources, if null
     *            the callers context will be used.
     * @param serverPrincipals the peer/server's principals to embed in each
     *            {@code ProtectionDomain}, or {@code null}
     * @throws SecurityException
     *             if a security manager exists and its {@code
     *             checkCreateClassLoader()} method doesn't allow creation of
     *             new {@code ClassLoader}s.
     */
    public RFC3986URLClassLoader( URL[] searchUrls,
                            ClassLoader parent,
                            URLStreamHandlerFactory factory,
                            AccessControlContext context,
                            Principal[] serverPrincipals)
    {
        super(searchUrls, parent, factory);  // ClassLoader protectes against finalizer attack.
        this.factory = factory;
        // capture the context of the thread that creates this URLClassLoader
        creationContext = context != null ? context : AccessController.getContext();
        int nbUrls = searchUrls.length;
        List<URL> origUrls = new ArrayList<URL>(nbUrls);
        handlerList = new ArrayList<URLHandler>(nbUrls);
        searchList = Collections.synchronizedList(new LinkedList<URL>());
        for (int i = 0; i < nbUrls; i++) {
            origUrls.add(searchUrls[i]);
            try {
                searchList.add(createSearchURL(searchUrls[i]));
            } catch (MalformedURLException e) {
            }
        }
        this.originalUrls = new CopyOnWriteArrayList<URL>(origUrls);
        this.serverPrincipals = serverPrincipals != null ? serverPrincipals.clone() : null;
    }

    /**
     * Calls DirtyChai's Principal-aware
     * {@code SecureClassLoader.defineClass(String, byte[], int, int, CodeSource, Principal[])}
     * when available, otherwise falls back to the standard
     * {@link #defineClass(String, byte[], int, int, CodeSource)}.
     * <p>
     * The principals to embed are read from the {@link #serverPrincipals} field
     * set at construction time; if that field is {@code null} the standard path
     * is used regardless of whether DirtyChai is present.
     *
     * @param name   binary class name (or {@code null})
     * @param b      class bytes
     * @param off    offset in {@code b}
     * @param len    byte count
     * @param cs     {@code CodeSource}, or {@code null}
     * @return the defined {@code Class}
     */
    Class<?> defineClassWithPrincipals(String name, byte[] b, int off, int len,
                                       CodeSource cs)
    {
        if (DIRTY_CHAI_DEFINE_BYTES != null
                && serverPrincipals != null
                && serverPrincipals.length > 0) {
            try {
                return (Class<?>) DIRTY_CHAI_DEFINE_BYTES.invoke(
                        this, name, b, off, len, cs, serverPrincipals);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Error) throw (Error) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                throw new RuntimeException("defineClass failed", cause);
            } catch (IllegalAccessException e) {
                logger.log(Level.FINE,
                        "DirtyChai defineClass(…,Principal[]) not accessible; using standard path", e);
            }
        }
        return defineClass(name, b, off, len, cs);
    }

    /**
     * Tries to locate and load the specified class using the known URLs. If the
     * class could be found, a class object representing the loaded class will
     * be returned.
     * 
     * The locking and synchronization strategy of this method is the 
     * responsibility of the caller.
     *
     * @param clsName
     *            the name of the class which has to be found.
     * @return the class that has been loaded.
     * @throws ClassNotFoundException
     *             if the specified class cannot be loaded.
     */
    @Override
    protected Class<?> findClass(final String clsName)
            throws ClassNotFoundException {
        Class<?> cls;
        try {
            cls = AccessController.doPrivileged(
                    new PrivilegedAction<Class<?>>() {
                        @Override
                        public Class<?> run() {
                            return findClassImpl(clsName);
                        }
                    }, creationContext);
        } catch (UnreadableClassException unread) {
            // A jar of the search path HAS the class and reading it failed.
            // That is reported with the IOException as the cause, as
            // java.net.URLClassLoader reports it.  It used to be a bare
            // ClassNotFoundException, which a caller cannot tell from "there
            // is no such class": the bytecode analysis engine, whose loader
            // this is under the service starter, took a Serializable super
            // type it could not read for an absent one and answered NA (Fable
            // review 2026-12-23; measured, SupertypeResolutionTest in
            // bytecode-analysis-engine-service).
            throw new ClassNotFoundException(clsName, unread.getCause());
        }
        if (cls != null) {
            return cls;
        }
        // As java.net.URLClassLoader this is a ClassNotFoundException; the cause
        // says that an element of the path was not searched (see unopenedElement).
        IOException unopened = unopenedElement;
        if (unopened != null) {
            throw new ClassNotFoundException(clsName, unopened);
        }
        throw new ClassNotFoundException(clsName);
    }

    /**
     * A jar of the search path has the class file and could not read it.
     * Carries the {@code IOException} from the handler to {@link #findClass},
     * past the handlers that are still asked for the class.
     */
    private static final class UnreadableClassException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnreadableClassException(IOException cause) {
            super(cause);
        }
    }

    /**
     * Returns an URL that will be checked if it contains the class or resource.
     * If the file component of the URL is not a directory, a Jar URL will be
     * created.
     * 
     * We need to modify this implementation to allow URLStreamHandlerFactory's
     * to use custom caching, such as the per ClassLoader caching used by
     * Apache Geronimo.  This would be very useful as it allows services
     * to upgrade themselves by reloading and replacing their proxy's.
     *
     * @return java.net.URL a test URL
     */
    private URL createSearchURL(URL url) throws MalformedURLException {
        if (url == null) {
            return url;
        }

        String protocol = url.getProtocol();

        if (isDirectory(url) || protocol.equals("jar")) { //$NON-NLS-1$
            return url;
        }
        if (factory == null) {
            return new URL("jar", "", //$NON-NLS-1$ //$NON-NLS-2$
                    -1, new StringBuilder().append(url.toString()).append("!/").toString()); //$NON-NLS-1$
        }
        // use jar protocol as the stream handler protocol
        return new URL("jar", "", //$NON-NLS-1$ //$NON-NLS-2$
                -1, new StringBuilder().append(url.toString()).append("!/").toString(), //$NON-NLS-1$
                factory.createURLStreamHandler("jar"));//$NON-NLS-1$
    }

    /**
     * Returns an URL referencing the specified resource or {@code null} if the
     * resource could not be found.
     *
     * @param name
     *            the name of the requested resource.
     * @return the URL which points to the given resource.
     */
    @Override
    public URL findResource(final String name) {
        if (name == null) {
            return null;
        }
        URL result = AccessController.doPrivileged(new PrivilegedAction<URL>() {
            @Override
            public URL run() {
                return findResourceImpl(name);
            }
        }, creationContext);
        SecurityManager sm;
        if (result != null && (sm = System.getSecurityManager()) != null) {
            try {
                sm.checkPermission(result.openConnection().getPermission());
            } catch (IOException e) {
                return null;
            } catch (SecurityException e) {
                return null;
            }
        }
        return result;
    }

    /**
     * Returns a URL among the given ones referencing the specified resource or
     * null if no resource could be found.
     *
     * @param resName java.lang.String the name of the requested resource
     * @return URL URL for the resource.
     */
    URL findResourceImpl(String resName) {
        int n = 0;

        while (true) {
            URLHandler handler = getHandler(n++);
            if (handler == null) {
                break;
            }
            URL res = handler.findResource(resName);
            if (res != null) {
                return res;
            }
        }
        return null;
    }

    URLHandler getHandler(int num) {
        synchronized (handlerList){
            if (num < handlerList.size()) {
                return handlerList.get(num);
            }

            makeNewHandler();
            if (num < handlerList.size()) {
                return handlerList.get(num);
            }
            return null;
        }
    }

    // synchronize on handlerList.
    private void makeNewHandler() {
        while (!searchList.isEmpty()) {
            URL nextCandidate = searchList.remove(0);
            if (nextCandidate == null) {  // luni.94=One of urls is null
                throw new NullPointerException(Messages.getString("luni.94")); //$NON-NLS-1$
            }
            Uri candidateKey = null;
            try {
                candidateKey = Uri.urlToUri(nextCandidate);
            } catch (URISyntaxException ex) {
                logger.log(Level.WARNING, new StringBuilder("Unable to parse URL").append(nextCandidate.toString()).toString(), ex);
            }
            if (!handlerMap.containsKey(candidateKey)) {
                URLHandler result;
                String protocol = nextCandidate.getProtocol();
                if (protocol.equals("jar")) { //$NON-NLS-1$
                    result = createURLJarHandler(nextCandidate);
                } else if (protocol.equals("file")) { //$NON-NLS-1$
                    result = createURLFileHandler(nextCandidate);
                } else {
                    result = createURLHandler(nextCandidate);
                }
                if (result != null) {
                    handlerMap.put(candidateKey, result);
                    handlerList.add(result);
                    return;
                }
            }
        }
    }

    private URLHandler createURLHandler(URL url) {
        return new URLHandler(url, this);
    }

    private URLHandler createURLFileHandler(URL url) {
        return new URLFileHandler(url, this);
    }

    /**
     * Opens the jar that {@code jarFileURL} names, for the handler that serves
     * its classes and resources.  The default fetches it through the JDK's
     * {@code jar:} URL connection, which downloads it on its own, apart from any
     * earlier read of the same URL.  A subclass that has already verified the
     * bytes of a jar overrides this to open exactly those bytes, so that what is
     * loaded is what was verified (CL-ATOMICDER-0015).
     *
     * @param jarFileURL the URL of the jar file itself, without the
     *        {@code jar:} prefix or the {@code !/} suffix
     * @return the opened jar, never {@code null}
     * @throws IOException if the jar cannot be opened
     */
    protected JarFile openJarFile(URL jarFileURL) throws IOException {
        JarURLConnection juc = (JarURLConnection) new URL(
                "jar", "", //$NON-NLS-1$ //$NON-NLS-2$
                new StringBuilder().append(jarFileURL.toExternalForm()).append("!/").toString()).openConnection(); //$NON-NLS-1$
        return juc.getJarFile();
    }

    /**
     * Whether this loader adds to its search path the jars that a loaded jar
     * names itself: through the {@code Class-Path} manifest attribute and the
     * {@code META-INF/INDEX.LIST} entry.  The default is {@code true}.  A
     * loader whose search path was verified up front returns {@code false}: a
     * jar named only by another jar's manifest has no verdict
     * (CL-ATOMICDER-0013).
     *
     * @return {@code true} to follow the references
     */
    protected boolean followsEmbeddedJarReferences() {
        return true;
    }

    private URLHandler createURLJarHandler(URL url) {
        String prefixName;
        String file = url.getFile();
        if (url.getFile().endsWith("!/")) { //$NON-NLS-1$
            prefixName = "";
        } else {
            int sepIdx = file.lastIndexOf("!/"); //$NON-NLS-1$
            if (sepIdx == -1) {
                // Invalid URL, don't look here again
                return null;
            }
            sepIdx += 2;
            prefixName = file.substring(sepIdx);
        }
        URL jarURL = null;
        try {
            jarURL = ((JarURLConnection) url
                    .openConnection()).getJarFileURL();
            JarFile jf = openJarFile(jarURL);
            URLJarHandler jarH = new URLJarHandler(url, jarURL, jf, prefixName, this);

            if (jarH.getIndex() == null && followsEmbeddedJarReferences()) {
                try {
                    Manifest manifest = jf.getManifest();
                    if (manifest != null) {
                        String classpath = manifest.getMainAttributes().getValue(
                                Attributes.Name.CLASS_PATH);
                        if (classpath != null) {
                            searchList.addAll(0, getInternalURLs(url, classpath));
                        }
                    }
                } catch (IOException e) {
                    referencesUnread(url, e);
                }
            }
            return jarH;
        } catch (IOException e) {
            couldNotOpen(url, jarURL, e);
        } catch (RuntimeException e) {
            throw failedToOpen(url, e);
        }
        return null;
    }

    /**
     * Remembers why a jar of the search path, or one an index names, could not
     * be opened, unless it is simply not there.  One warning for each jar.
     * <p>
     * A jar that is not there is not remembered: it stays an ordinary absence.
     * A jar of the search path has left the search list by now and is not
     * asked for again; one that an index names is tried again at the next
     * lookup, so a jar that appears later is still found.  So is a jar an index
     * names that failed to open and is fetched over the network.
     */
    private void couldNotOpen(URL url, URL jarURL, IOException e) {
        // Java throws FileNotFoundException for a file that is there and will
        // not open (held by another process, no permission), so for a jar in
        // the file system the file itself is asked (Opus review 2026-12-23;
        // measured on Windows, RFC3986URLClassLoaderLookupTest).
        if (!meansNotThere(e) || isFileThatIsThere(jarURL)) {
            unopenedElement = e;
            if (failedJars.add(url.toExternalForm())) {
                logger.log(Level.WARNING,
                        "A jar of the search path cannot be opened: {0}: {1}",
                        new Object[]{url, e});
            }
        }
    }

    /**
     * Remembers that the jars a jar of the search path names, in its
     * {@code Class-Path} or its index, are unknown because that could not be
     * read.  They are not searched.  The loader used to go on as if the jar
     * named none, so a class one of them holds read as a class that does not
     * exist (Fable review round 6, 2026-12-23; measured,
     * RFC3986URLClassLoaderLookupTest).  Where it is the index, the jar's own
     * classes are still served; a manifest that cannot be read fails each of
     * them too, because it is read to define every class of the jar.
     */
    private void referencesUnread(URL url, IOException e) {
        logger.log(Level.WARNING,
                "The jars that a jar of the search path names cannot be read and are not searched: {0}: {1}",
                new Object[]{url, e});
        unopenedElement = e;
    }

    /**
     * Remembers that opening a jar of the search path ended in a
     * {@code RuntimeException}, a {@code SecurityException} when the loader
     * may not read the file, and returns it to be thrown on.  The lookup that
     * met it is given it, as before.  The jar has left the search list by
     * then, so the lookups after it found nothing in it and said nothing: a
     * class it holds read as a class that does not exist (Fable review round 6,
     * 2026-12-23; measured, RFC3986URLClassLoaderLookupTest).
     */
    private RuntimeException failedToOpen(URL url, RuntimeException e) {
        unopenedElement = new IOException(new StringBuilder("A jar of the search path could not be opened: ")
                .append(url).toString(), e);
        if (failedJars.add(url.toExternalForm())) {
            logger.log(Level.WARNING, "Opening a jar of the search path failed: {0}: {1}", new Object[]{url, e});
        }
        return e;
    }

    /**
     * A search path may name jars and files that do not exist; that is an
     * ordinary absence.  Any other failure leaves it unknown what is there.
     */
    private static boolean meansNotThere(IOException e) {
        return e instanceof FileNotFoundException || e instanceof java.nio.file.NoSuchFileException;
    }

    /**
     * Whether {@code jarURL} is a {@code file:} URL of a file that exists.  The
     * name is read as the JDK's {@code jar:} handler reads it: {@code %XX}
     * escapes are decoded and a {@code +} stays a {@code +}; a host other than
     * the local one makes it a UNC name.
     *
     * @param jarURL the URL of a jar, or {@code null}
     */
    static boolean isFileThatIsThere(URL jarURL) {
        if (jarURL == null || !"file".equalsIgnoreCase(jarURL.getProtocol())) { //$NON-NLS-1$
            return false;
        }
        String path = jarURL.getFile();
        try {
            path = URIEncoderDecoder.decode(path);
        } catch (UnsupportedEncodingException e) {
            // UTF-8 is always supported
        } catch (IllegalArgumentException notAnEscape) {
            // a '%' that starts no escape: the name as it is written
        }
        String host = jarURL.getHost();
        if (host != null && !host.isEmpty() && !"localhost".equalsIgnoreCase(host) && !"~".equals(host)) { //$NON-NLS-1$ //$NON-NLS-2$
            path = new StringBuilder("//").append(host).append(path).toString(); //$NON-NLS-1$
        }
        return new File(path).isFile();
    }

    /**
     * Defines a new package using the information extracted from the specified
     * manifest.
     *
     * @param packageName
     *            the name of the new package.
     * @param manifest
     *            the manifest containing additional information for the new
     *            package.
     * @param url
     *            the URL to the code source for the new package.
     * @return the created package.
     * @throws IllegalArgumentException
     *             if a package with the given name already exists.
     */
    @Override
    protected Package definePackage(String packageName, Manifest manifest,
                                    URL url) throws IllegalArgumentException {
        Attributes mainAttributes = manifest.getMainAttributes();
        String dirName = new StringBuilder().append(packageName.replace('.', '/')).append("/").toString(); //$NON-NLS-1$
        Attributes packageAttributes = manifest.getAttributes(dirName);
        boolean noEntry = false;
        if (packageAttributes == null) {
            noEntry = true;
            packageAttributes = mainAttributes;
        }
        String specificationTitle = packageAttributes
                .getValue(Attributes.Name.SPECIFICATION_TITLE);
        if (specificationTitle == null && !noEntry) {
            specificationTitle = mainAttributes
                    .getValue(Attributes.Name.SPECIFICATION_TITLE);
        }
        String specificationVersion = packageAttributes
                .getValue(Attributes.Name.SPECIFICATION_VERSION);
        if (specificationVersion == null && !noEntry) {
            specificationVersion = mainAttributes
                    .getValue(Attributes.Name.SPECIFICATION_VERSION);
        }
        String specificationVendor = packageAttributes
                .getValue(Attributes.Name.SPECIFICATION_VENDOR);
        if (specificationVendor == null && !noEntry) {
            specificationVendor = mainAttributes
                    .getValue(Attributes.Name.SPECIFICATION_VENDOR);
        }
        String implementationTitle = packageAttributes
                .getValue(Attributes.Name.IMPLEMENTATION_TITLE);
        if (implementationTitle == null && !noEntry) {
            implementationTitle = mainAttributes
                    .getValue(Attributes.Name.IMPLEMENTATION_TITLE);
        }
        String implementationVersion = packageAttributes
                .getValue(Attributes.Name.IMPLEMENTATION_VERSION);
        if (implementationVersion == null && !noEntry) {
            implementationVersion = mainAttributes
                    .getValue(Attributes.Name.IMPLEMENTATION_VERSION);
        }
        String implementationVendor = packageAttributes
                .getValue(Attributes.Name.IMPLEMENTATION_VENDOR);
        if (implementationVendor == null && !noEntry) {
            implementationVendor = mainAttributes
                    .getValue(Attributes.Name.IMPLEMENTATION_VENDOR);
        }

        return definePackage(packageName, specificationTitle,
                specificationVersion, specificationVendor, implementationTitle,
                implementationVersion, implementationVendor, isSealed(manifest,
                dirName) ? url : null);
    }

    private boolean isSealed(Manifest manifest, String dirName) {
        Attributes mainAttributes = manifest.getMainAttributes();
        String value = mainAttributes.getValue(Attributes.Name.SEALED);
        boolean sealed = value != null && value.toLowerCase(Locale.getDefault()).equals("true"); //$NON-NLS-1$
        Attributes attributes = manifest.getAttributes(dirName);
        if (attributes != null) {
            value = attributes.getValue(Attributes.Name.SEALED);
            if (value != null) {
                sealed = value.toLowerCase(Locale.getDefault()).equals("true"); //$NON-NLS-1$
            }
        }
        return sealed;
    }

    /**
     * returns URLs referenced in the string classpath.
     *
     * @param root
     *            the jar URL that classpath is related to
     * @param classpath
     *            the relative URLs separated by spaces
     * @return URL[] the URLs contained in the string classpath.
     */
    private ArrayList<URL> getInternalURLs(URL root, String classpath) {
        // Class-path attribute is composed of space-separated values.
        StringTokenizer tokenizer = new StringTokenizer(classpath);
        ArrayList<URL> addedURLs = new ArrayList<URL>();
        String file = root.getFile();
        int jarIndex = file.lastIndexOf("!/") - 1; //$NON-NLS-1$
        int index = file.lastIndexOf("/", jarIndex) + 1; //$NON-NLS-1$
        if (index == 0) {
            index = file.lastIndexOf(
                    System.getProperty("file.separator"), jarIndex) + 1; //$NON-NLS-1$
        }
        file = file.substring(0, index);
        while (tokenizer.hasMoreElements()) {
            String element = tokenizer.nextToken();
            if (!element.equals("")) { //$NON-NLS-1$
                try {
                    // Take absolute path case into consideration
                    URL url = new URL(new URL(file), element);
                    addedURLs.add(createSearchURL(url));
                } catch (MalformedURLException e) {
                    // Nothing is added
                }
            }
        }
        return addedURLs;
    }

    Class<?> findClassImpl(String className) {
        char dot = '.';
        char slash = '/';
        int len = className.length();
        char[] name = new char [len + 6];
        // Poplulate name
        className.getChars(0,len, name, 0);
        ".class".getChars(0, 6, name, len);
        // Replace dots with slashes up to len and remember the index of the last slash.
        int lastSlash = -1;
        for (int i = 0; i < len; i++){ // len excludes ".class"
            if (name[i] == dot) {
                name[i] = slash;
                lastSlash = i;
            }
        }
        // Create our new classFileName
        String classFileName = new String(name);
        // Share the underlying char[] of classFileName with packageName
        String packageName = null;
        if (lastSlash != -1) {
            packageName = classFileName.substring(0, lastSlash);
        }
        // Query our URLHandlers for the class.
        UnreadableClassException unread = null;
        int n = 0;
        while (true) {
            URLHandler handler = getHandler(n++);
            if (handler == null) {
                break;
            }
            try {
                Class<?> res = handler.findClass(packageName, classFileName, className);
                if (res != null) {
                    return res;
                }
            } catch (UnreadableClassException e) {
                // Another element of the search path may still have the class.
                if (unread == null) {
                    unread = e;
                }
            }
        }
        if (unread != null) {
            throw unread;
        }
        return null;

    }
    
    /**
     * Java 6 compatible implementation that overrides Java 7 URLClassLoader.close()
     * 
     * URLClassLoader implements Closeable in Java 7 to allow resources such
     * as open jar files to be released.
     * 
     * Closes any open resources and prevents this ClassLoader loading any
     * additional classes or resources.
     * 
     * TODO: Add support for nested Exceptions when support for Java 6 is dropped. 
     * 
     * @throws IOException if closing any file opened by this ClassLoader 
     * causes an IOException, only the first instance is thrown.
     */
    public void close() throws IOException {
        synchronized (searchList){
            searchList.clear(); // Prevent any new searches.
        }
        IOException first = null;
        synchronized (handlerList){
            Iterator<URLHandler> it = handlerList.iterator();
            while (it.hasNext()){
                try {
                    it.next().close();
                } catch (IOException e){
                    if (first == null) first = e;
                    else {
                        // Log it because it can't be included in returned exceptions.
                        logger.log(Level.WARNING, "Unable to close URLHandler during URLClassLoader close()", e);
                    }
                }
            }
            handlerList.clear();
            handlerMap.clear();
            if (first != null) throw first;
        }
        // This ClassLoader is no longer able to load any new resources.
    }

}
