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

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;


/**
 * The messages of this web application in one language: a {@code LocalStrings} file of its own jar, read with its own
 * class loader and kept by the web application itself.
 * <p>
 * It gives what a {@code StringManager} of the server gives, and is not one, because the server keeps those for the
 * whole JVM under the name of the package, first come first kept. A web application that is deployed again while the
 * server runs is a new copy with the same package: it was handed the messages of the copy before it, so that a text
 * that had changed was the old one and a text that was new was missing. The classic manager cannot have that
 * trouble, its messages are part of the server.
 */
final class Messages {

    private static final String RESOURCE = Constants.Package.replace('.', '/') + "/LocalStrings";

    private final Properties texts;
    private final Messages fallback;
    private final Locale locale;


    private Messages(Properties texts, Messages fallback, Locale locale) {
        this.texts = texts;
        this.fallback = fallback;
        this.locale = locale;
    }


    /**
     * The messages of the file that has no language in its name, which are in English.
     *
     * @return the messages
     *
     * @throws IllegalStateException if the web application has no such file
     */
    static Messages base() {
        Properties texts = read("");
        if (texts == null) {
            throw new IllegalStateException(RESOURCE + ".properties");
        }
        return new Messages(texts, null, Locale.ENGLISH);
    }


    /**
     * The translation for a language, when the web application has one. Only the file is looked for: nothing is kept
     * anywhere for a language that has no translation.
     *
     * @param wanted      the language, with or without a country
     * @param withCountry {@code true} for the translation of the language in that country, {@code false} for the
     *                        translation of the language
     * @param base        the messages that the translation is laid over
     *
     * @return the translation, or {@code null} when there is none
     */
    static Messages translation(Locale wanted, boolean withCountry, Messages base) {
        String language = wanted.getLanguage();
        String country = wanted.getCountry();
        if (language.isEmpty() || withCountry && country.isEmpty()) {
            return null;
        }
        try {
            Locale.Builder builder = new Locale.Builder().setLanguage(language);
            if (withCountry) {
                builder.setRegion(country);
            }
            Locale found = builder.build();
            Properties texts = read('_' + found.getLanguage() + (withCountry ? '_' + found.getCountry() : ""));
            return texts == null ? null : new Messages(texts, base, found);
        } catch (IllformedLocaleException e) {
            return null;
        }
    }


    private static Properties read(String suffix) {
        InputStream in = Messages.class.getClassLoader().getResourceAsStream(RESOURCE + suffix + ".properties");
        if (in == null) {
            return null;
        }
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            Properties texts = new Properties();
            texts.load(reader);
            return texts;
        } catch (IOException e) {
            return null;
        }
    }


    /**
     * @param key the name of a message
     *
     * @return the text of the message, or {@code null} when there is no such message
     */
    String getString(String key) {
        if (key == null) {
            throw new IllegalArgumentException("key");
        }
        String text = texts.getProperty(key);
        return text == null && fallback != null ? fallback.getString(key) : text;
    }


    /**
     * @param key  the name of a message
     * @param args what the message is about
     *
     * @return the text of the message with the arguments in their places; the name of the message stands in for a
     *             message that does not exist
     */
    String getString(String key, Object... args) {
        String text = getString(key);
        if (text == null) {
            text = key;
        }
        MessageFormat format = new MessageFormat(text);
        format.setLocale(locale);
        return format.format(args, new StringBuffer(), null).toString();
    }


    /**
     * @return the language of the messages
     */
    Locale getLocale() {
        return locale;
    }


    /**
     * @return the names of the messages of this file (without those of the file it is laid over)
     */
    Set<String> names() {
        return texts.stringPropertyNames();
    }
}
