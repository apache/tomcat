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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.loader.WebappLoader;
import org.apache.catalina.tribes.group.ChannelInterceptorBase;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor;
import org.apache.catalina.tribes.group.interceptors.TcpFailureDetector;
import org.apache.catalina.tribes.membership.McastService;
import org.apache.catalina.tribes.transport.nio.NioReceiver;
import org.apache.catalina.tribes.transport.nio.PooledParallelSender;
import org.apache.catalina.util.StandardSessionIdGenerator;
import org.apache.coyote.http2.Http2Protocol;
import org.apache.tomcat.util.descriptor.web.ContextEjb;
import org.apache.tomcat.util.descriptor.web.ContextEnvironment;
import org.apache.tomcat.util.descriptor.web.ContextLocalEjb;
import org.apache.tomcat.util.descriptor.web.ContextResource;
import org.apache.tomcat.util.descriptor.web.ContextResourceEnvRef;
import org.apache.tomcat.util.descriptor.web.ContextResourceLink;
import org.apache.tomcat.util.descriptor.web.ContextService;
import org.apache.tomcat.util.http.Rfc6265CookieProcessor;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.net.SSLHostConfigPreSharedKey;

/**
 * The configuration editor lists the attributes of some components by hand, because their classes have no descriptor
 * that says them. Such a list stands for a class of Tomcat, and goes out of step with it without anybody noticing: a
 * setting that the class gets is not offered, and one that it loses or renames fails when it is used. This test
 * notices both.
 */
public class TestManager2AttributeLists {

    private static final Set<Class<?>> SIMPLE =
            Set.of(boolean.class, int.class, long.class, String.class, String[].class);

    /*
     * What a class has a setter for and its list leaves out, as it is today. It is here so that the test fails for
     * a new setting of Tomcat, which is then either added to the list in ConfigApiServlet (with its description) or
     * put here on purpose. Some of these are no settings of an administrator at all (a counter or a state that has a
     * setter, the text form of a setting that is listed); most are settings that the editor does not offer, and
     * which of those it should offer is a question of its own.
     */
    private static final Map<String, Set<String>> LEFT_OUT = new LinkedHashMap<>();
    static {
        LEFT_OUT.put("sslHostConfig", Set.of("certificateRevocationListFile", "certificateVerificationAsString",
                "enabledCiphers", "enabledProtocols", "ocspEnabled", "ocspSoftFail", "ocspTimeout", "ocspVerifyFlags",
                "tls13RenegotiationAvailable"));
        LEFT_OUT.put("loader", Set.of("domain", "throwOnFailure"));
        LEFT_OUT.put("sessionIdGenerator", Set.of("secureRandomAlgorithm", "secureRandomProvider", "throwOnFailure"));
        LEFT_OUT.put("channel",
                Set.of("jmxEnabled", "optionFlag", "pskDigest", "pskIdentity", "pskProtocol", "secure"));
        LEFT_OUT.put("membership", Set.of("bind", "domain", "recoveryCounter"));
        LEFT_OUT.put("receiver", Set.of("daemon", "direct", "host", "maxIdleTime", "maxTasks", "minTasks", "ooBInline",
                "rxBufSize", "securePort", "soLingerOn", "soLingerTime", "soTrafficClass", "timeout", "txBufSize",
                "udpRxBufSize", "udpTxBufSize", "useBufferPool"));
        LEFT_OUT.put("transport", Set.of("attempt", "connectTime", "keepAliveCount", "keepAliveTime", "maxWait",
                "ooBInline", "port", "requestCount", "rxBufSize", "soLingerOn", "soLingerTime", "soTrafficClass",
                "throwOnFailedAck", "txBufSize", "udpBased", "udpRxBufSize", "udpTxBufSize"));
        LEFT_OUT.put("interceptor MessageDispatchInterceptor", Set.of("optionFlag"));
        LEFT_OUT.put("interceptor TcpFailureDetector", Set.of("optionFlag"));
        for (String entry : new String[] { "resourceLink", "resourceEnvRef", "environment", "ejb", "localEjb" }) {
            LEFT_OUT.put(entry, Set.of("lookupName"));
        }
        LEFT_OUT.put("serviceRef", Set.of("jaxrpcmappingfile", "largeIcon", "lookupName", "serviceqname",
                "serviceqnameLocalpart", "serviceqnameNamespaceURI", "smallIcon"));
    }


    private static Map<String, Object> components() {
        Map<String, Object> components = new LinkedHashMap<>();
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        components.put("sslHostConfig", sslHostConfig);
        components.put("certificate", new SSLHostConfigCertificate(sslHostConfig, SSLHostConfigCertificate.Type.RSA));
        components.put("preSharedKey", new SSLHostConfigPreSharedKey(sslHostConfig));
        components.put("loader", new WebappLoader());
        components.put("cookieProcessor", new Rfc6265CookieProcessor());
        components.put("sessionIdGenerator", new StandardSessionIdGenerator());
        components.put("upgradeProtocol", new Http2Protocol());
        components.put("channel", new GroupChannel());
        components.put("membership", new McastService());
        components.put("receiver", new NioReceiver());
        components.put("transport", new PooledParallelSender());
        components.put("interceptor MessageDispatchInterceptor", new MessageDispatchInterceptor());
        components.put("interceptor TcpFailureDetector", new TcpFailureDetector());
        components.put("interceptor", new ChannelInterceptorBase() {
        });
        components.put("resource", new ContextResource());
        components.put("resourceLink", new ContextResourceLink());
        components.put("resourceEnvRef", new ContextResourceEnvRef());
        components.put("environment", new ContextEnvironment());
        components.put("ejb", new ContextEjb());
        components.put("localEjb", new ContextLocalEjb());
        components.put("serviceRef", new ContextService());
        return components;
    }


    private static Map<String, Boolean> listed(String key, Object component) {
        String type = key.contains(" ") ? key.substring(0, key.indexOf(' ')) : key;
        Map<String, Boolean> names = ConfigApiServlet.explicitAttributeNames(component, type);
        Assert.assertFalse("No attribute list for " + key, names.isEmpty());
        return names;
    }


    /*
     * Every attribute of a list is one that its class has: it can be read, and one that the list says can be changed
     * has a setter. A setting that Tomcat renames or takes away is found here, and not by the administrator who
     * tries to change it.
     */
    @Test
    public void testListedAttributesAreSettingsOfTheClass() {
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, Object> entry : components().entrySet()) {
            Class<?> type = entry.getValue().getClass();
            for (Map.Entry<String, Boolean> attribute : listed(entry.getKey(), entry.getValue()).entrySet()) {
                String name = attribute.getKey();
                String property = Character.toUpperCase(name.charAt(0)) + name.substring(1);
                if (find(type, "get" + property, 0) == null && find(type, "is" + property, 0) == null) {
                    missing.add(entry.getKey() + ": " + name + " cannot be read");
                }
                if (attribute.getValue().booleanValue() && find(type, "set" + property, 1) == null) {
                    missing.add(entry.getKey() + ": " + name + " cannot be set");
                }
            }
        }
        Assert.assertEquals("Attributes of the lists in ConfigApiServlet that their classes do not have", List.of(),
                missing);
    }


    /*
     * Every setting of a class is in its list, or is left out knowingly. A setting that Tomcat adds is found here,
     * and is then listed or left out on purpose.
     */
    @Test
    public void testSettingsOfTheClassAreListedOrLeftOutOnPurpose() {
        Map<String, Set<String>> unknown = new LinkedHashMap<>();
        Map<String, Set<String>> stale = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : components().entrySet()) {
            Set<String> settings = settingsOf(entry.getValue().getClass());
            Set<String> listed = listed(entry.getKey(), entry.getValue()).keySet();
            Set<String> leftOut = LEFT_OUT.getOrDefault(entry.getKey(), Set.of());
            Set<String> notKnown = new TreeSet<>(settings);
            notKnown.removeAll(listed);
            notKnown.removeAll(leftOut);
            if (!notKnown.isEmpty()) {
                unknown.put(entry.getKey(), notKnown);
            }
            // What is said to be left out and is listed after all, or is no setting of the class any more
            Set<String> notLeftOut = new TreeSet<>(leftOut);
            notLeftOut.removeIf(name -> settings.contains(name) && !listed.contains(name));
            if (!notLeftOut.isEmpty()) {
                stale.put(entry.getKey(), notLeftOut);
            }
        }
        Assert.assertEquals("Settings that the lists in ConfigApiServlet do not have: add them there, with their " +
                "descriptions, or to LEFT_OUT of this test", Map.of(), unknown);
        Assert.assertEquals("Entries of LEFT_OUT that are listed by now, or are no settings any more", Map.of(), stale);
    }


    /*
     * The settings of a class: what has a public setter for a value of a simple type and can be read back.
     */
    private static Set<String> settingsOf(Class<?> type) {
        Set<String> settings = new TreeSet<>();
        for (Method method : type.getMethods()) {
            String name = method.getName();
            if (!name.startsWith("set") || name.length() == 3 || method.getParameterCount() != 1 ||
                    Modifier.isStatic(method.getModifiers()) || !SIMPLE.contains(method.getParameterTypes()[0]) ||
                    method.isAnnotationPresent(Deprecated.class)) {
                continue;
            }
            String property = name.substring(3);
            if (find(type, "get" + property, 0) != null || find(type, "is" + property, 0) != null) {
                settings.add(Character.toLowerCase(property.charAt(0)) + property.substring(1));
            }
        }
        return settings;
    }


    private static Method find(Class<?> type, String name, int parameters) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) {
                return method;
            }
        }
        return null;
    }
}
