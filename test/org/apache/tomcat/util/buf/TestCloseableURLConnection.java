/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.util.buf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.JarURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import org.junit.Assert;
import org.junit.Test;

public class TestCloseableURLConnection {

    @Test
    public void testDelegation() throws Exception {
        TesterConnection inner = new TesterConnection();
        CloseableURLConnection c = new CloseableURLConnection(inner);
        Assert.assertSame(inner, c.getConnection());
        // The wrapper disables caching on the connection it wraps
        Assert.assertFalse(inner.getUseCaches());
        Assert.assertFalse(c.getUseCaches());

        c.setUseCaches(true);
        Assert.assertTrue(c.getUseCaches());
        Assert.assertTrue(inner.getUseCaches());
        boolean defaultUseCaches = c.getDefaultUseCaches();
        try {
            c.setDefaultUseCaches(!defaultUseCaches);
            Assert.assertEquals(Boolean.valueOf(!defaultUseCaches), Boolean.valueOf(c.getDefaultUseCaches()));
            Assert.assertEquals(Boolean.valueOf(!defaultUseCaches), Boolean.valueOf(inner.getDefaultUseCaches()));
        } finally {
            inner.setDefaultUseCaches(defaultUseCaches);
        }

        c.setConnectTimeout(1000);
        Assert.assertEquals(1000, c.getConnectTimeout());
        Assert.assertEquals(1000, inner.getConnectTimeout());
        c.setReadTimeout(2000);
        Assert.assertEquals(2000, c.getReadTimeout());
        Assert.assertEquals(2000, inner.getReadTimeout());
        c.setDoInput(false);
        Assert.assertFalse(c.getDoInput());
        Assert.assertFalse(inner.getDoInput());
        c.setDoOutput(true);
        Assert.assertTrue(c.getDoOutput());
        Assert.assertTrue(inner.getDoOutput());
        c.setAllowUserInteraction(true);
        Assert.assertTrue(c.getAllowUserInteraction());
        Assert.assertTrue(inner.getAllowUserInteraction());
        c.setIfModifiedSince(3000);
        Assert.assertEquals(3000, c.getIfModifiedSince());
        Assert.assertEquals(3000, inner.getIfModifiedSince());
        c.setRequestProperty("a", "1");
        c.addRequestProperty("a", "2");
        Assert.assertEquals("2", c.getRequestProperty("a"));
        Assert.assertEquals(inner.getRequestProperties(), c.getRequestProperties());
        Assert.assertEquals(2, c.getRequestProperties().get("a").size());

        c.connect();
        Assert.assertTrue(inner.connectCalled);
        Assert.assertSame(inner.out, c.getOutputStream());
        Assert.assertSame(inner.getURL(), c.getURL());
        Assert.assertEquals("tester", c.toString());
        Assert.assertEquals("text/plain", c.getContentType());
        Assert.assertEquals(1, c.getContentLength());
        Assert.assertEquals(2, c.getContentLengthLong());
        Assert.assertEquals(6, c.getLastModified());
        Assert.assertEquals("gzip", c.getContentEncoding());
        Assert.assertEquals(4, c.getExpiration());
        Assert.assertEquals(5, c.getDate());
        Assert.assertEquals(Collections.singletonMap("name", Collections.singletonList("value")), c.getHeaderFields());
        Assert.assertEquals("value-name", c.getHeaderField("name"));
        Assert.assertEquals(11, c.getHeaderFieldInt("name", 10));
        Assert.assertEquals(12, c.getHeaderFieldLong("name", 10));
        Assert.assertEquals(13, c.getHeaderFieldDate("name", 10));
        Assert.assertEquals("key1", c.getHeaderFieldKey(1));
        Assert.assertEquals("value1", c.getHeaderField(1));
        Assert.assertEquals("content", c.getContent());
        Assert.assertEquals(Integer.valueOf(2), c.getContent(new Class<?>[] { String.class, Integer.class }));
    }


    @SuppressWarnings("deprecation")
    @Test(expected = UnsupportedOperationException.class)
    public void testGetPermission() throws Exception {
        try (CloseableURLConnection c = new CloseableURLConnection(new TesterConnection())) {
            c.getPermission();
        }
    }


    @Test
    public void testCloseTrackedStream() throws Exception {
        TesterConnection inner = new TesterConnection();
        CloseableURLConnection c = new CloseableURLConnection(inner);
        InputStream is = c.getInputStream();
        Assert.assertSame(is, c.getInputStream());
        c.close();
        // Only the tracked stream was opened and it was closed
        Assert.assertEquals(1, inner.streams.opened);
        Assert.assertEquals(1, inner.streams.closed);
    }


    @Test
    public void testCloseTrackedStreamFails() throws Exception {
        TesterConnection inner = new TesterConnection();
        inner.streams.failClose = true;
        CloseableURLConnection c = new CloseableURLConnection(inner);
        c.getInputStream();
        c.close();
        Assert.assertEquals(1, inner.streams.opened);
        Assert.assertEquals(0, inner.streams.closed);
    }


    @Test
    public void testCloseOpensAndClosesStream() throws Exception {
        TesterConnection inner = new TesterConnection();
        new CloseableURLConnection(inner).close();
        Assert.assertEquals(1, inner.streams.opened);
        Assert.assertEquals(1, inner.streams.closed);
    }


    @Test
    public void testCloseOpenStreamFails() throws Exception {
        TesterConnection inner = new TesterConnection();
        inner.streams.failOpen = true;
        new CloseableURLConnection(inner).close();
        Assert.assertEquals(0, inner.streams.opened);
    }


    @Test
    public void testCloseNoStream() throws Exception {
        TesterConnection inner = new TesterConnection();
        inner.streams.noStream = true;
        new CloseableURLConnection(inner).close();
        Assert.assertEquals(0, inner.streams.opened);
    }


    @Test
    public void testCloseFileUrl() throws Exception {
        File f = File.createTempFile("test", ".txt");
        try {
            URL url = f.toURI().toURL();
            try (CloseableURLConnection c = new CloseableURLConnection(url)) {
                Assert.assertEquals(url, c.getURL());
            }
        } finally {
            Assert.assertTrue(f.delete());
        }
    }


    @Test
    public void testCloseJdkJarClosesJarFile() throws Exception {
        doTestCloseJdkJarClosesJarFile("!/entry.txt");
    }


    /*
     * There is no input stream for a URL that refers to the whole JAR, so the JarFile has to be closed directly.
     */
    @Test
    public void testCloseJdkJarWithoutEntryClosesJarFile() throws Exception {
        doTestCloseJdkJarClosesJarFile("!/");
    }


    private void doTestCloseJdkJarClosesJarFile(String entry) throws Exception {
        File f = createJar();
        try {
            URL url = URI.create("jar:" + f.toURI() + entry).toURL();
            CloseableURLConnection c = new CloseableURLConnection(url);
            JarFile jarFile = ((JarURLConnection) c.getConnection()).getJarFile();
            Assert.assertNotNull(jarFile.getEntry("entry.txt"));
            c.close();
            Assert.assertThrows(IllegalStateException.class, () -> jarFile.getEntry("entry.txt"));
        } finally {
            Assert.assertTrue(f.delete());
        }
    }


    @Test
    public void testCloseJdkJarWithCachesLeavesJarFileOpen() throws Exception {
        File f = createJar();
        try {
            URL url = URI.create("jar:" + f.toURI() + "!/entry.txt").toURL();
            // Another user of the JarFile that the JDK caches for this JAR
            JarURLConnection other = (JarURLConnection) url.openConnection();
            other.setUseCaches(true);
            // Closing the cached JarFile also removes it from the cache
            try (JarFile shared = other.getJarFile()) {
                CloseableURLConnection c = new CloseableURLConnection(url);
                c.setUseCaches(true);
                Assert.assertSame(shared, ((JarURLConnection) c.getConnection()).getJarFile());
                c.close();
                // Throws an IllegalStateException if the JarFile has been closed
                Assert.assertNotNull(shared.getEntry("entry.txt"));
            }
        } finally {
            Assert.assertTrue(f.delete());
        }
    }


    @Test
    public void testCloseJdkJarMissing() throws Exception {
        // A new directory, so nothing can already exist in it
        File dir = Files.createTempDirectory("test").toFile();
        try {
            File f = new File(dir, "does-not-exist.jar");
            URL url = URI.create("jar:" + f.toURI() + "!/entry.txt").toURL();
            new CloseableURLConnection(url).close();
        } finally {
            Assert.assertTrue(dir.delete());
        }
    }


    @Test
    public void testCloseOtherJar() throws Exception {
        TesterJarConnection inner = new TesterJarConnection();
        new CloseableURLConnection(inner).close();
        // Not the JDK's connection, so the JarFile is left alone and the stream is closed
        Assert.assertEquals(0, inner.jarFileRequests);
        Assert.assertEquals(1, inner.streams.closed);
    }


    @Test
    public void testCloseJarWithCaches() throws Exception {
        TesterJarConnection inner = new TesterJarConnection();
        CloseableURLConnection c = new CloseableURLConnection(inner);
        c.setUseCaches(true);
        c.close();
        // A cached JarFile may be shared, so it is left alone and the stream is closed
        Assert.assertEquals(0, inner.jarFileRequests);
        Assert.assertEquals(1, inner.streams.closed);
    }


    @Test
    public void testCloseJarOpenStreamFails() throws Exception {
        TesterJarConnection inner = new TesterJarConnection();
        inner.streams.failOpen = true;
        new CloseableURLConnection(inner).close();
        Assert.assertEquals(0, inner.streams.opened);
    }


    @Test
    public void testCloseJarNoStream() throws Exception {
        TesterJarConnection inner = new TesterJarConnection();
        inner.streams.noStream = true;
        new CloseableURLConnection(inner).close();
        Assert.assertEquals(0, inner.streams.opened);
    }


    @Test
    public void testCloseHttp() throws Exception {
        TesterHttpConnection inner = new TesterHttpConnection();
        new CloseableURLConnection(inner).close();
        // No stream is opened just to close it
        Assert.assertEquals(0, inner.streams.opened);
        Assert.assertTrue(inner.disconnected);
    }


    @Test
    public void testCloseHttpTrackedStream() throws Exception {
        TesterHttpConnection inner = new TesterHttpConnection();
        CloseableURLConnection c = new CloseableURLConnection(inner);
        c.getInputStream();
        c.close();
        Assert.assertEquals(1, inner.streams.opened);
        Assert.assertEquals(1, inner.streams.closed);
        Assert.assertTrue(inner.disconnected);
    }


    private static File createJar() throws IOException {
        File f = File.createTempFile("test", ".jar");
        try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(f))) {
            jos.putNextEntry(new JarEntry("entry.txt"));
            jos.write('a');
        }
        return f;
    }


    private static URL url(String spec) {
        try {
            return URI.create(spec).toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException(e);
        }
    }


    /*
     * Counts the streams opened and closed by a tester connection, and fails to open or close them, or provides no
     * stream, on request.
     */
    private static class StreamCounter {
        int opened;
        int closed;
        boolean failOpen;
        boolean failClose;
        boolean noStream;

        InputStream open() throws IOException {
            if (failOpen) {
                throw new IOException();
            }
            if (noStream) {
                return null;
            }
            opened++;
            return new ByteArrayInputStream(new byte[0]) {
                @Override
                public void close() throws IOException {
                    if (failClose) {
                        throw new IOException();
                    }
                    closed++;
                }
            };
        }
    }


    /*
     * Returns a distinct value from each getter that CloseableURLConnection delegates.
     */
    private static class TesterConnection extends URLConnection {

        final StreamCounter streams = new StreamCounter();
        final OutputStream out = new ByteArrayOutputStream();
        boolean connectCalled;

        TesterConnection() {
            super(url("http://localhost/test"));
        }

        @Override
        public void connect() {
            connectCalled = true;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return streams.open();
        }

        @Override
        public OutputStream getOutputStream() {
            return out;
        }

        @Override
        public String getContentType() {
            return "text/plain";
        }

        @Override
        public int getContentLength() {
            return 1;
        }

        @Override
        public long getContentLengthLong() {
            return 2;
        }

        @Override
        public long getLastModified() {
            // Not 3, which is what the superclass would obtain from getHeaderFieldDate()
            return 6;
        }

        @Override
        public String getContentEncoding() {
            return "gzip";
        }

        @Override
        public long getExpiration() {
            return 4;
        }

        @Override
        public long getDate() {
            return 5;
        }

        @Override
        public Map<String,List<String>> getHeaderFields() {
            return Collections.singletonMap("name", Collections.singletonList("value"));
        }

        @Override
        public String getHeaderField(String name) {
            return "value-" + name;
        }

        @Override
        public int getHeaderFieldInt(String name, int defaultValue) {
            return defaultValue + 1;
        }

        @Override
        public long getHeaderFieldLong(String name, long defaultValue) {
            return defaultValue + 2;
        }

        @Override
        public long getHeaderFieldDate(String name, long defaultValue) {
            return defaultValue + 3;
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return "key" + n;
        }

        @Override
        public String getHeaderField(int n) {
            return "value" + n;
        }

        @Override
        public Object getContent() {
            return "content";
        }

        @Override
        @SuppressWarnings("rawtypes")
        public Object getContent(Class[] classes) {
            return Integer.valueOf(classes.length);
        }

        @Override
        public String toString() {
            return "tester";
        }
    }


    private static class TesterJarConnection extends JarURLConnection {

        final StreamCounter streams = new StreamCounter();
        int jarFileRequests;

        TesterJarConnection() throws MalformedURLException {
            super(url("jar:file:/test.jar!/entry.txt"));
        }

        @Override
        public JarFile getJarFile() throws IOException {
            jarFileRequests++;
            throw new IOException();
        }

        @Override
        public void connect() {
            // NO-OP
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return streams.open();
        }
    }


    private static class TesterHttpConnection extends HttpURLConnection {

        final StreamCounter streams = new StreamCounter();
        boolean disconnected;

        TesterHttpConnection() {
            super(url("http://localhost/test"));
        }

        @Override
        public void connect() {
            // NO-OP
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void disconnect() {
            disconnected = true;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return streams.open();
        }
    }
}
