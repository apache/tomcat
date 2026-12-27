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

import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.MappingMatch;

import org.apache.catalina.mapper.MappingData;

/**
 * Holds servlet mapping data for a single request.
 */
public class ApplicationMapping {

    private final MappingData mappingData;

    private volatile HttpServletMapping mapping = null;

    /**
     * Constructs a new ApplicationMapping.
     *
     * @param mappingData the mapping data
     */
    public ApplicationMapping(MappingData mappingData) {
        this.mappingData = mappingData;
    }

    /**
     * Returns the HttpServletMapping for this request.
     *
     * @return the servlet mapping
     */
    public HttpServletMapping getHttpServletMapping() {
        if (mapping == null) {
            String servletName;
            if (mappingData.wrapper == null) {
                servletName = "";
            } else {
                servletName = mappingData.wrapper.getName();
            }
            if (mappingData.matchType == null) {
                mapping = new MappingImpl("", "", null, servletName);
            } else {
                switch (mappingData.matchType) {
                    case CONTEXT_ROOT:
                        mapping = new MappingImpl("", "", mappingData.matchType, servletName);
                        break;
                    case DEFAULT:
                        mapping = new MappingImpl("", "/", mappingData.matchType, servletName);
                        break;
                    case EXACT:
                        mapping = new MappingImpl(mappingData.wrapperPath.toString().substring(1),
                                mappingData.wrapperPath.toString(), mappingData.matchType, servletName);
                        break;
                    case EXTENSION:
                        String path = mappingData.wrapperPath.toString();
                        int extIndex = path.lastIndexOf('.');
                        mapping = new MappingImpl(path.substring(1, extIndex), "*" + path.substring(extIndex),
                                mappingData.matchType, servletName);
                        break;
                    case PATH:
                        String wrapperPath = mappingData.wrapperPath.toString();
                        String pathInfo = mappingData.pathInfo.toString();
                        if (mappingData.jspWildCardPath != null) {
                            // The wrapper path holds the full path for a JSP wildcard mapping
                            if (wrapperPath.length() > mappingData.jspWildCardPath.length()) {
                                pathInfo = wrapperPath.substring(mappingData.jspWildCardPath.length());
                            }
                            wrapperPath = mappingData.jspWildCardPath;
                        }
                        String matchValue;
                        if (pathInfo == null) {
                            matchValue = null;
                        } else {
                            matchValue = pathInfo.substring(1);
                        }
                        mapping = new MappingImpl(matchValue, wrapperPath + "/*", mappingData.matchType, servletName);
                        break;
                }
            }
        }

        return mapping;
    }

    /**
     * Recycles this mapping for reuse.
     */
    public void recycle() {
        mapping = null;
    }

    /*
     * Not a record. The record accessors would be found by EL first and they are not accessible.
     */
    private static class MappingImpl implements HttpServletMapping {

        private final String matchValue;
        private final String pattern;
        private final MappingMatch mappingType;
        private final String servletName;

        MappingImpl(String matchValue, String pattern, MappingMatch mappingType, String servletName) {
            this.matchValue = matchValue;
            this.pattern = pattern;
            this.mappingType = mappingType;
            this.servletName = servletName;
        }

        @Override
        public String getMatchValue() {
            return matchValue;
        }

        @Override
        public String getPattern() {
            return pattern;
        }

        @Override
        public String getServletName() {
            return servletName;
        }

        @Override
        public MappingMatch getMappingMatch() {
            return mappingType;
        }
    }
}
