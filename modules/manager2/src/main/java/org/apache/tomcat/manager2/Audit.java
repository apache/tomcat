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
package org.apache.tomcat.manager2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;


/**
 * What a request that changes something adds to its line in the audit log (see {@link AuditFilter}): what it was
 * about, and the code of the error it ended with. The filter opens a record for the request on its thread and closes
 * it when the request is answered. The servlets write to the record that is open; outside such a request there is
 * none, and what they write goes nowhere.
 * <p>
 * A detail names what was changed: the user, the roles, the node of the configuration. It never is a value that can
 * be a secret: no password, no value of an attribute, no session id.
 */
final class Audit {

    private static final ThreadLocal<Audit> CURRENT = new ThreadLocal<>();

    private final List<String> details = new ArrayList<>();

    private String errorCode;


    private Audit() {
    }


    static void begin() {
        CURRENT.set(new Audit());
    }


    /**
     * Close the record of the request on this thread.
     *
     * @return the record, or {@code null} when none was open
     */
    static Audit end() {
        Audit audit = CURRENT.get();
        CURRENT.remove();
        return audit;
    }


    /**
     * Add what the request is about, as a name and what it names: {@code user [alice]}.
     *
     * @param name  what kind of thing it is
     * @param value the thing: a name, a list of names, an id. Nothing is added for {@code null}
     */
    static void detail(String name, Object value) {
        Audit audit = CURRENT.get();
        if (audit != null && value != null) {
            String text;
            if (value instanceof Collection<?> collection) {
                StringBuilder joined = new StringBuilder();
                for (Object item : collection) {
                    joined.append(joined.isEmpty() ? "" : ", ").append(item);
                }
                text = joined.toString();
            } else {
                text = String.valueOf(value);
            }
            audit.details.add(name + " [" + text + "]");
        }
    }


    static void error(String code) {
        Audit audit = CURRENT.get();
        if (audit != null) {
            audit.errorCode = code;
        }
    }


    List<String> getDetails() {
        return details;
    }


    String getErrorCode() {
        return errorCode;
    }
}
