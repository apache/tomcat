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
package org.apache.tomcat.util.log;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.juli.logging.Log;
import org.easymock.EasyMock;

public class TestUserDataHelper {

    private static final String SUPPRESSION_TIME = "org.apache.juli.logging.UserDataHelper.SUPPRESSION_TIME";

    private String originalSuppressionTime;
    private Log log;

    @Before
    public void setUp() {
        originalSuppressionTime = System.getProperty(SUPPRESSION_TIME);

        log = EasyMock.createMock(Log.class);
        EasyMock.expect(Boolean.valueOf(log.isInfoEnabled())).andReturn(Boolean.TRUE).anyTimes();
        EasyMock.expect(Boolean.valueOf(log.isDebugEnabled())).andReturn(Boolean.TRUE).anyTimes();
        EasyMock.replay(log);
    }

    @After
    public void tearDown() {
        if (originalSuppressionTime == null) {
            System.clearProperty(SUPPRESSION_TIME);
        } else {
            System.setProperty(SUPPRESSION_TIME, originalSuppressionTime);
        }
    }

    @Test
    public void testFirstMessageAtInfo() {
        doTestFirstMessageAtInfo("3600");
    }

    @Test
    public void testFirstMessageAtInfoInfiniteSuppression() {
        doTestFirstMessageAtInfo("-1");
    }

    private void doTestFirstMessageAtInfo(String suppressionTime) {
        System.setProperty(SUPPRESSION_TIME, suppressionTime);
        UserDataHelper helper = new UserDataHelper(log);

        // Nothing has been logged so there is nothing to suppress
        Assert.assertEquals(UserDataHelper.Mode.INFO_THEN_DEBUG, helper.getNextMode());
        // Suppressed
        Assert.assertEquals(UserDataHelper.Mode.DEBUG, helper.getNextMode());
        Assert.assertEquals(UserDataHelper.Mode.DEBUG, helper.getNextMode());
    }

    @Test
    public void testMessageAtInfoAfterSuppressionTime() throws Exception {
        System.setProperty(SUPPRESSION_TIME, "1");
        UserDataHelper helper = new UserDataHelper(log);

        Assert.assertEquals(UserDataHelper.Mode.INFO_THEN_DEBUG, helper.getNextMode());
        Thread.sleep(1100);
        Assert.assertEquals(UserDataHelper.Mode.INFO_THEN_DEBUG, helper.getNextMode());
    }
}
