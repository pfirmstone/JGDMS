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
package net.jini.loader.pref;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.Permission;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.apache.river.api.net.PrivateJarCopy;

/**
 * The stream handler of the resource URLs of one verified jar.  The URL reads
 * the same as the remote jar's ({@code jar:http://host/a.jar!/name}), so that
 * callers that compare, print or resolve against it see what they saw before;
 * opening it reads the private copy of the verified bytes.  With the JDK's own
 * {@code jar:} handler the resource came from a second download, which the
 * codebase server could answer with other bytes than were hashed (measured
 * 2026-12-23).
 *
 * <p>The handler stays with the URL, and with URLs resolved against it.  A URL
 * built again from the string does not have it: that is an ordinary download by
 * whoever built it, with that code's own permissions.
 */
final class VerifiedResourceHandler extends URLStreamHandler {

    private final String jarURL;
    private final PrivateJarCopy copy;

    /**
     * @param jarURL the external form of the jar's URL, the one it was
     *        downloaded from and verified under
     * @param copy the private copy of the verified bytes
     */
    VerifiedResourceHandler(String jarURL, PrivateJarCopy copy) {
        this.jarURL = jarURL;
        this.copy = copy;
    }

    @Override
    protected URLConnection openConnection(URL url) throws IOException {
        Connection connection = new Connection(url, copy);
        // A relative reference can climb out of the jar; nothing else was verified under this URL.
        if (!jarURL.equals(connection.getJarFileURL().toExternalForm())) {
            throw new IOException(new StringBuilder().append(url)
                    .append(" is not in the verified jar ").append(jarURL).toString());
        }
        return connection;
    }

    /** A reference starting {@code /} is resolved inside the jar, as the {@code jar:} handler does. */
    @Override
    protected void parseURL(URL url, String spec, int start, int limit) {
        String file = url.getFile();
        int bang = file == null ? -1 : file.indexOf("!/");
        if (bang >= 0 && spec.startsWith("/", start)) {
            setURL(url, url.getProtocol(), "", -1, null, null,
                    new StringBuilder(file.substring(0, bang + 1)).append(spec, start, limit).toString(),
                    null, url.getRef());
            return;
        }
        super.parseURL(url, spec, start, limit);
    }

    private static final class Connection extends JarURLConnection {

        private final PrivateJarCopy copy;

        Connection(URL url, PrivateJarCopy copy) throws IOException {
            super(url);
            this.copy = copy;
        }

        /** As the {@code jar:} connection of the JDK: a URL naming an entry the jar has not does not connect. */
        @Override
        public void connect() throws IOException {
            if (!connected) {
                if (getEntryName() == null) {
                    getJarFile();
                } else {
                    entry();
                }
                connected = true;
            }
        }

        /** The jar's date as the download gave it, {@code 0} if it gave none. */
        @Override
        public long getLastModified() {
            return copy.sourceLastModified();
        }

        @Override
        public JarFile getJarFile() throws IOException {
            try {
                return copy.jarFile();
            } catch (IllegalStateException closed) {
                throw new IOException("the verified copy of the codebase is closed", closed);
            }
        }

        private JarEntry entry() throws IOException {
            String name = getEntryName();
            if (name == null) {
                throw new IOException(new StringBuilder("no entry name in ").append(getURL()).toString());
            }
            JarEntry entry = getJarFile().getJarEntry(name);
            if (entry == null) {
                throw new FileNotFoundException(new StringBuilder().append(getURL()).toString());
            }
            return entry;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            connect();
            return getJarFile().getInputStream(entry());
        }

        @Override
        public long getContentLengthLong() {
            try {
                return entry().getSize();
            } catch (IOException e) {
                return -1L;
            }
        }

        @Override
        public int getContentLength() {
            long length = getContentLengthLong();
            return length > Integer.MAX_VALUE ? -1 : (int) length;
        }

        @Override
        public String getContentType() {
            String name = getEntryName();
            String type = name == null ? "x-java/jar" : guessContentTypeFromName(name);
            return type == null ? "content/unknown" : type;
        }

        /** As for the remote jar: a security manager asks what it asked before. */
        @Override
        public Permission getPermission() throws IOException {
            return getJarFileURL().openConnection().getPermission();
        }
    }
}
