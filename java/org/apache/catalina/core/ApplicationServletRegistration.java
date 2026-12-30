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
package org.apache.catalina.core;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.ServletSecurityElement;

import org.apache.catalina.Context;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Wrapper;
import org.apache.catalina.util.ParameterMap;
import org.apache.tomcat.util.buf.UDecoder;
import org.apache.tomcat.util.res.StringManager;

/**
 * Dynamic servlet registration implementation.
 */
public class ApplicationServletRegistration implements ServletRegistration.Dynamic {

    /**
     * The string manager for this package.
     */
    private static final StringManager sm = StringManager.getManager(ApplicationServletRegistration.class);

    private final Wrapper wrapper;
    private final Context context;
    private ServletSecurityElement constraint;

    /**
     * Constructs a new ApplicationServletRegistration.
     *
     * @param wrapper the servlet wrapper
     * @param context the servlet context
     */
    public ApplicationServletRegistration(Wrapper wrapper, Context context) {
        this.wrapper = wrapper;
        this.context = context;

    }

    @Override
    public String getClassName() {
        return wrapper.getServletClass();
    }

    @Override
    public String getInitParameter(String name) {
        return wrapper.findInitParameter(name);
    }

    @Override
    public Map<String,String> getInitParameters() {
        ParameterMap<String,String> result = new ParameterMap<>();

        String[] parameterNames = wrapper.findInitParameters();

        for (String parameterName : parameterNames) {
            result.put(parameterName, wrapper.findInitParameter(parameterName));
        }

        result.setLocked(true);
        return result;
    }

    @Override
    public String getName() {
        return wrapper.getName();
    }

    @Override
    public boolean setInitParameter(String name, String value) {
        if (name == null || value == null) {
            throw new IllegalArgumentException(
                    sm.getString("applicationServletRegistration.nullInitParam", name, value));
        }
        checkState();
        if (getInitParameter(name) != null) {
            return false;
        }

        wrapper.addInitParameter(name, value);

        return true;
    }

    @Override
    public Set<String> setInitParameters(Map<String,String> initParameters) {

        Set<String> conflicts = new HashSet<>();

        for (Map.Entry<String,String> entry : initParameters.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException(
                        sm.getString("applicationServletRegistration.nullInitParams", entry.getKey(), entry.getValue()));
            }
            if (getInitParameter(entry.getKey()) != null) {
                conflicts.add(entry.getKey());
            }
        }

        checkState();

        // Have to add in a separate loop since spec requires no updates at all
        // if there is an issue
        if (conflicts.isEmpty()) {
            for (Map.Entry<String,String> entry : initParameters.entrySet()) {
                setInitParameter(entry.getKey(), entry.getValue());
            }
        }

        return conflicts;
    }

    @Override
    public void setAsyncSupported(boolean asyncSupported) {
        checkState();
        wrapper.setAsyncSupported(asyncSupported);
    }

    @Override
    public void setLoadOnStartup(int loadOnStartup) {
        wrapper.setLoadOnStartup(loadOnStartup);
    }

    @Override
    public void setMultipartConfig(MultipartConfigElement multipartConfig) {
        wrapper.setMultipartConfigElement(multipartConfig);
    }

    @Override
    public void setRunAsRole(String roleName) {
        wrapper.setRunAs(roleName);
    }

    @Override
    public Set<String> setServletSecurity(ServletSecurityElement constraint) {
        if (constraint == null) {
            throw new IllegalArgumentException(sm.getString("applicationServletRegistration.setServletSecurity.iae",
                    getName(), context.getName()));
        }

        if (!context.getState().equals(LifecycleState.STARTING_PREP)) {
            throw new IllegalStateException(sm.getString("applicationServletRegistration.setServletSecurity.ise",
                    getName(), context.getName()));
        }

        this.constraint = constraint;
        return context.addServletSecurity(this, constraint);
    }


    @SuppressWarnings("deprecation")
    @Override
    public Set<String> addMapping(String... urlPatterns) {
        if (urlPatterns == null || urlPatterns.length == 0) {
            throw new IllegalArgumentException(
                    sm.getString("applicationServletRegistration.nullUrlPatterns", getName(), context.getName()));
        }

        String[] decodedUrlPatterns = new String[urlPatterns.length];
        for (int i = 0; i < urlPatterns.length; i++) {
            if (urlPatterns[i] == null) {
                throw new IllegalArgumentException(sm.getString("applicationServletRegistration.nullUrlPattern"));
            }
            if (context.getUrlPatternsProvidedInDecodedForm()) {
                decodedUrlPatterns[i] = urlPatterns[i];
            } else {
                decodedUrlPatterns[i] = UDecoder.URLDecode(urlPatterns[i], StandardCharsets.UTF_8);
            }
        }

        checkState();

        Set<String> conflicts = new HashSet<>();
        Set<String> overrides = new HashSet<>();

        for (int i = 0; i < decodedUrlPatterns.length; i++) {
            String wrapperName = context.findServletMapping(decodedUrlPatterns[i]);
            // Only a pattern mapped to a different servlet is a conflict
            if (wrapperName != null && !wrapperName.equals(wrapper.getName())) {
                Wrapper mapped = (Wrapper) context.findChild(wrapperName);
                if (mapped.isOverridable()) {
                    /*
                     * Some Wrappers (from global and host web.xml) may be overridden rather than generating a conflict.
                     * Changes as a result of this method should be all or nothing so note the overrides until the check
                     * for conflicts has completed.
                     */
                    overrides.add(decodedUrlPatterns[i]);
                } else {
                    // The conflicts list the original URL patterns passed
                    conflicts.add(urlPatterns[i]);
                }
            }
        }

        if (!conflicts.isEmpty()) {
            return conflicts;
        }

        // No conflicts, remove the mappings that are about to be overridden
        overrides.forEach(p -> context.removeServletMapping(p));

        for (String urlPattern : decodedUrlPatterns) {
            context.addServletMapping(urlPattern, wrapper.getName());
        }

        if (constraint != null) {
            context.addServletSecurity(this, constraint);
        }

        return Collections.emptySet();
    }

    @Override
    public Collection<String> getMappings() {

        Set<String> result = new HashSet<>();
        String servletName = wrapper.getName();

        String[] urlPatterns = context.findServletMappings();
        for (String urlPattern : urlPatterns) {
            String name = context.findServletMapping(urlPattern);
            if (name.equals(servletName)) {
                result.add(urlPattern);
            }
        }
        return result;
    }

    @Override
    public String getRunAsRole() {
        return wrapper.getRunAs();
    }


    private void checkState() {
        // The specification requires an IllegalStateException if the
        // ServletContext has already been initialised. A stricter check
        // (only allowing calls during STARTING_PREP, as used by
        // setServletSecurity()) risks breaking existing applications that
        // configure registrations before the context starts, so the looser
        // test below only rejects calls made once the context is available.
        if (context.getState().isAvailable()) {
            throw new IllegalStateException(sm.getString("applicationServletRegistration.ise", getName(),
                    context.getName()));
        }
    }

}
