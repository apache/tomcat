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
package org.apache.tomcat.util.descriptor.web;

import org.junit.Assert;
import org.junit.Test;

/**
 * Test case for {@link ErrorPage}.
 */
public class TestErrorPage {

    @Test
    public void testEqualsIdentical() {
        ErrorPage errorPage1 = new ErrorPage();
        errorPage1.setErrorCode(404);
        errorPage1.setLocation("/404.html");

        ErrorPage errorPage2 = new ErrorPage();
        errorPage2.setErrorCode(404);
        errorPage2.setLocation("/404.html");

        Assert.assertEquals(errorPage1, errorPage1);
        Assert.assertEquals(errorPage1, errorPage2);
        Assert.assertEquals(errorPage2, errorPage1);
        Assert.assertEquals(errorPage1.hashCode(), errorPage2.hashCode());
    }

    @Test
    public void testEqualsIdenticalExceptionType() {
        ErrorPage errorPage1 = new ErrorPage();
        errorPage1.setExceptionType("java.lang.IllegalArgumentException");
        errorPage1.setLocation("/iae.html");

        ErrorPage errorPage2 = new ErrorPage();
        errorPage2.setExceptionType("java.lang.IllegalArgumentException");
        errorPage2.setLocation("/iae.html");

        Assert.assertEquals(errorPage1, errorPage2);
        Assert.assertEquals(errorPage1.hashCode(), errorPage2.hashCode());
    }

    @Test
    public void testNotEquals() {
        ErrorPage errorPage = new ErrorPage();
        errorPage.setErrorCode(404);
        errorPage.setLocation("/404.html");

        ErrorPage differentErrorCode = new ErrorPage();
        differentErrorCode.setErrorCode(500);
        differentErrorCode.setLocation("/404.html");

        ErrorPage differentLocation = new ErrorPage();
        differentLocation.setErrorCode(404);
        differentLocation.setLocation("/other.html");

        ErrorPage exceptionTypeInsteadOfErrorCode = new ErrorPage();
        exceptionTypeInsteadOfErrorCode.setExceptionType("java.lang.IllegalArgumentException");
        exceptionTypeInsteadOfErrorCode.setLocation("/404.html");

        Assert.assertNotEquals(errorPage, null);
        Assert.assertNotEquals(errorPage, "404");
        Assert.assertNotEquals(errorPage, differentErrorCode);
        Assert.assertNotEquals(errorPage, differentLocation);
        Assert.assertNotEquals(errorPage, exceptionTypeInsteadOfErrorCode);
    }

    @Test
    public void testDefaultErrorPage() {
        // The default error page uses error code 0
        ErrorPage errorPage1 = new ErrorPage();
        errorPage1.setLocation("/index.html");

        ErrorPage errorPage2 = new ErrorPage();
        errorPage2.setLocation("/index.html");

        Assert.assertEquals("0", errorPage1.getName());
        Assert.assertEquals(errorPage1, errorPage2);
    }
}
