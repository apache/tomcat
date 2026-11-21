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

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;


/**
 * The messages of this web application, for the language of a request.
 * <p>
 * They are read from the jar of the web application and kept here, which is to say by the copy of the web
 * application that is deployed: see {@link Messages} for why they are not taken from the server.
 * <p>
 * Messages written to a response are in the language of the client, when there is a translation for one of the
 * languages of its {@code Accept-Language} header. {@link LocaleFilter} binds those languages to the request thread;
 * {@link #sm()} returns the messages for them, and the messages in English outside of request processing (context
 * initialization, background collection).
 */
final class Strings {


    /**
     * The locales of the current request, set by {@link LocaleFilter}.
     */
    private static final ThreadLocal<RequestLocales> REQUEST_LOCALES = new ThreadLocal<>();


    /**
     * The messages in English, which every translation is laid over.
     */
    private static final Messages BASE = Messages.base();


    /**
     * The translations that were looked for, by the name of the language (with a country, when it was looked for
     * with one): the translation, or nothing when the web application has none. Languages come from requests, so the
     * number that is remembered has a limit.
     */
    private static final Map<String,Optional<Messages>> TRANSLATIONS = new ConcurrentHashMap<>();

    private static final int TRANSLATIONS_REMEMBERED = 64;


    /**
     * @return the messages of this web application in English
     */
    static Messages manager() {
        return BASE;
    }


    /**
     * The messages for the current request: those of the first language of the client that there is a translation
     * for, or the ones in English when there is none or no request is bound to the thread.
     *
     * @return the messages for the current request
     */
    static Messages sm() {
        RequestLocales requestLocales = REQUEST_LOCALES.get();
        if (requestLocales == null) {
            return manager();
        }
        if (requestLocales.resolved == null) {
            requestLocales.resolved = resolve(requestLocales.locales);
        }
        return requestLocales.resolved;
    }


    /**
     * The messages for the languages sent by the client of the given request.
     *
     * @param request the current request
     *
     * @return the messages for the languages of the request
     */
    static Messages manager(HttpServletRequest request) {
        List<Locale> locales = new ArrayList<>();
        Enumeration<Locale> requested = request.getLocales();
        while (requested.hasMoreElements()) {
            locales.add(requested.nextElement());
        }
        return resolve(locales);
    }


    /**
     * Bind the locales sent by the client to the current thread, for the duration of the request.
     *
     * @param request the current request
     */
    static void bindRequest(HttpServletRequest request) {
        REQUEST_LOCALES.set(new RequestLocales(request.getLocales()));
    }


    /**
     * Remove the request locales bound to the current thread.
     */
    static void unbindRequest() {
        REQUEST_LOCALES.remove();
    }


    /**
     * The messages for the requested languages: the first translation that is for exactly a requested language and
     * country, then the first that is for a requested language alone (so that a request for a regional variant
     * uses a translation that only has the language), and the messages in English when there is neither.
     */
    private static Messages resolve(List<Locale> requested) {
        for (boolean withCountry : new boolean[] { true, false }) {
            for (Locale locale : requested) {
                if (locale == null || locale.getLanguage().isEmpty()) {
                    continue;
                }
                Messages translation = translation(locale, withCountry || locale.getCountry().isEmpty());
                if (translation != null) {
                    return translation;
                }
            }
        }
        return BASE;
    }


    private static Messages translation(Locale locale, boolean exact) {
        boolean withCountry = exact && !locale.getCountry().isEmpty();
        String name = withCountry ? locale.getLanguage() + '_' + locale.getCountry() : locale.getLanguage();
        Optional<Messages> known = TRANSLATIONS.get(name);
        if (known == null) {
            known = Optional.ofNullable(Messages.translation(locale, withCountry, BASE));
            if (TRANSLATIONS.size() < TRANSLATIONS_REMEMBERED) {
                TRANSLATIONS.put(name, known);
            }
        }
        return known.orElse(null);
    }


    /**
     * The names of the messages in English that start with the given prefix.
     *
     * @param prefix the prefix, or {@code null} for all names
     *
     * @return the matching names
     */
    static Set<String> keys(String prefix) {
        Set<String> all = BASE.names();
        if (prefix == null) {
            return all;
        }
        Set<String> result = new HashSet<>();
        for (String key : all) {
            if (key.startsWith(prefix)) {
                result.add(key);
            }
        }
        return result;
    }


    /**
     * The locales of a request and the lazily resolved manager for them.
     */
    private static final class RequestLocales {

        private final List<Locale> locales;
        private Messages resolved;


        private RequestLocales(Enumeration<Locale> requested) {
            this.locales = new ArrayList<>();
            if (requested != null) {
                while (requested.hasMoreElements()) {
                    locales.add(requested.nextElement());
                }
            }
        }
    }


    private Strings() {
        // Utility class, do not instantiate
    }
}
