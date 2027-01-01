/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.tomcat.manager2;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.Serial;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.apache.catalina.Server;
import org.xml.sax.Attributes;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * The text of {@code conf/server.xml}, for somebody who edits the file itself: how it is read and written, whether
 * Tomcat could start with it, and whether it is still the file that is in use.
 * <p>
 * Tomcat reads the file when it starts, and never again. A text that it cannot use is noticed at the next start,
 * when there is no Tomcat any more to put it right with. So a text is looked at before it is written.
 */
final class ServerXml {

    /**
     * What the file had when Tomcat read it, or when the configuration that is in use was written to it: a system
     * property with the digest of the file. The key of the server is the end of the name. Like an unsaved change (see
     * {@link Unsaved}) this has to be known for longer than this web application lives.
     */
    private static final String IN_USE = "org.apache.tomcat.manager2.serverXmlInUse.";

    /**
     * For a file that was changed after the start of Tomcat and before anybody looked: what is in use is not known.
     */
    private static final String UNKNOWN = "unknown";

    private static final Pattern ENCODING =
            Pattern.compile("^\\uFEFF?<\\?xml\\s[^>]*?encoding\\s*=\\s*[\"']([A-Za-z][A-Za-z0-9._-]*)[\"']");

    /**
     * The elements that say of which class they are, because there is no usual one. Tomcat does not start when one of
     * them does not.
     */
    private static final Set<String> CLASS_REQUIRED = Set.of("CacheStrategy", "Channel", "ChannelListener", "Cluster",
            "ClusterListener", "CredentialHandler", "Deployer", "Interceptor", "JarResources", "Listener",
            "LocalMember", "Member", "Membership", "MembershipListener", "PostResources", "PreResources", "Realm",
            "Receiver", "Sender", "Store", "Transport", "UpgradeProtocol", "Valve");


    private ServerXml() {
        // Static methods only
    }


    // ------------------------------------------------------ Reading and writing


    static String text(byte[] file) {
        if (file.length > 1 && (file[0] == (byte) 0xFE && file[1] == (byte) 0xFF ||
                file[0] == (byte) 0xFF && file[1] == (byte) 0xFE)) {
            return new String(file, StandardCharsets.UTF_16);
        }
        // The first line has no other characters than those that every encoding has.
        return new String(file, encodingOf(new String(file, StandardCharsets.ISO_8859_1)));
    }


    /**
     * The encoding that a text says it is in. Without a word about it, it is the one that XML has then.
     */
    static Charset encodingOf(String text) {
        Matcher matcher = ENCODING.matcher(text);
        try {
            return matcher.find() ? Charset.forName(matcher.group(1)) : StandardCharsets.UTF_8;
        } catch (IllegalArgumentException e) {
            // There is no such encoding, which is what the check of the text finds as well.
            return StandardCharsets.UTF_8;
        }
    }


    /**
     * A text as it is written to the file, which keeps the line ends it has: a browser sends plain line feeds,
     * whatever was loaded.
     *
     * @param text    the text
     * @param current the file as it is
     *
     * @return the text for the file
     *
     * @throws Problem when the encoding of the file does not have a character of the text
     */
    static String forFile(String text, byte[] current) throws Problem {
        Charset encoding = encodingOf(text);
        CharsetEncoder encoder = encoding.newEncoder();
        if (!encoder.canEncode(text)) {
            int line = 1;
            for (int i = 0; i < text.length(); i = text.offsetByCodePoints(i, 1)) {
                String character = Character.toString(text.codePointAt(i));
                if (!encoder.canEncode(character)) {
                    throw new Problem(line, Strings.sm().getString("manager2.serverXmlCharacter", character,
                            encoding.name()));
                }
                line += "\n".equals(character) ? 1 : 0;
            }
        }
        return text(current).contains("\r\n") ? text.replace("\r\n", "\n").replace("\n", "\r\n") : text;
    }


    // ----------------------------------------------------------------- Checking


    /**
     * Look for what would keep Tomcat from starting: a file that cannot be read as XML or is about something else,
     * and an element without the class it needs or with one that is not there.
     *
     * @param file    the content of the file
     * @param isClass whether the server has a class of this name
     *
     * @throws Problem the first thing that was found
     */
    static void check(byte[] file, Predicate<String> isClass) throws Problem, IOException {
        try {
            // Read the way Tomcat reads it, except that nothing is fetched that the file refers to.
            SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.newSAXParser().parse(new ByteArrayInputStream(file), new Checker(isClass));
        } catch (Problem e) {
            throw e;
        } catch (SAXParseException e) {
            throw new Problem(e.getLineNumber(), e.getMessage());
        } catch (IOException e) {
            // The parser reads from memory: this is an encoding that does not exist, or bytes that are none of it.
            throw new Problem(1, String.valueOf(e.getMessage()));
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException(e);
        }
    }


    private static final class Checker extends DefaultHandler {

        private final Predicate<String> isClass;
        private Locator locator = null;
        private boolean isInside = false;


        private Checker(Predicate<String> isClass) {
            this.isClass = isClass;
        }


        @Override
        public void setDocumentLocator(Locator locator) {
            this.locator = locator;
        }


        @Override
        public void startElement(String uri, String localName, String name, Attributes attributes) throws Problem {
            if (!isInside && !"Server".equals(name)) {
                throw problem("manager2.serverXmlRoot", name);
            }
            isInside = true;
            String className = attributes.getValue("className");
            if (className == null) {
                if (CLASS_REQUIRED.contains(name)) {
                    throw problem("manager2.serverXmlNoClass", name);
                }
            } else if (!className.contains("${") && !isClass.test(className) &&
                    !("Listener".equals(name) && "true".equals(attributes.getValue("optional")))) {
                // The value of a property is only known when Tomcat starts, and it starts without an optional listener.
                throw problem("manager2.serverXmlClass", className);
            }
        }


        private Problem problem(String key, String value) {
            return new Problem(locator == null ? 1 : locator.getLineNumber(), Strings.sm().getString(key, value));
        }


        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    }


    /**
     * What is wrong with a text, and in which line.
     */
    static final class Problem extends SAXException {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int line;


        Problem(int line, String message) {
            super(message);
            this.line = Math.max(1, line);
        }


        int getLine() {
            return line;
        }
    }


    // ------------------------------------------------------------- What is in use


    /**
     * Whether the file was changed since Tomcat has read it, by whomever and with whatever, so that the next start
     * finds something else than what is in use. A file that has its old content again was not changed.
     */
    static boolean isEdited(Server server, File file) throws IOException {
        if (!file.isFile()) {
            return false;
        }
        String now = digest(Files.readAllBytes(file.toPath()));
        boolean isOld = file.lastModified() < ManagementFactory.getRuntimeMXBean().getStartTime();
        Object inUse = System.getProperties().computeIfAbsent(IN_USE + Unsaved.key(server),
                name -> isOld ? now : UNKNOWN);
        return !now.equals(inUse);
    }


    /**
     * The configuration that is in use was written to the file.
     */
    static void isInUse(Server server, File file) throws IOException {
        System.setProperty(IN_USE + Unsaved.key(server), digest(Files.readAllBytes(file.toPath())));
    }


    private static String digest(byte[] file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
        } catch (NoSuchAlgorithmException e) {
            // Every Java has it.
            throw new IllegalStateException(e);
        }
    }
}
