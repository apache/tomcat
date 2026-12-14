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
package org.apache.catalina.startup;

import java.io.PrintWriter;

import jakarta.annotation.Resource;
import jakarta.annotation.Resources;
import jakarta.servlet.http.HttpServlet;

/**
 * Base class with {@code @Resource} annotated members that are inherited by
 * subclasses. Used to test the processing of inherited resource annotations.
 */
@Resource(name = "inheritedClassEnvEntry1", type = String.class)
@Resources({@Resource(name = "inheritedClassEnvEntry2", type = String.class)})
public class TesterServletInheritedResourcesBase extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Resource
    private int inheritedEnvEntry1;

    private int inheritedEnvEntry2;

    @Resource
    public void setInheritedEnvEntry2(int inheritedEnvEntry2) {
        this.inheritedEnvEntry2 = inheritedEnvEntry2;
    }

    protected void writeInheritedResources(PrintWriter writer) {
        writer.print("inheritedEnvEntry1: " + inheritedEnvEntry1);
        writer.print(" inheritedEnvEntry2: " + inheritedEnvEntry2);
    }
}
