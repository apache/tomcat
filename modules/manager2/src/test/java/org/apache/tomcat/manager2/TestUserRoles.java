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

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.Role;
import org.apache.catalina.users.MemoryUserDatabase;

/**
 * How the users API gets the role that it gives to a user or a group.
 */
public class TestUserRoles {

    /*
     * Two requests that give out the same new role at the same time both find that the role is not there, and both
     * create it. The database hands the second one nothing, and that nothing was stored as a role of the user:
     * after that, the database could neither be saved nor listed.
     */
    @Test
    public void testRoleThatAnotherRequestCreatesInBetween() {
        MemoryUserDatabase db = new MemoryUserDatabase() {
            private boolean asked = false;

            @Override
            public Role findRole(String rolename) {
                if (!asked) {
                    // The other request, between the look of this one and its creation
                    asked = true;
                    Assert.assertNotNull(super.createRole(rolename, null));
                    return null;
                }
                return super.findRole(rolename);
            }
        };
        Role role = UsersApiServlet.findOrCreateRole(db, "ops");
        Assert.assertNotNull("Nothing in the place of the role", role);
        Assert.assertEquals("ops", role.getRolename());
        Assert.assertSame(role, db.findRole("ops"));

        // A role that is there, and one that is not
        Assert.assertSame(role, UsersApiServlet.findOrCreateRole(db, "ops"));
        Assert.assertEquals("new", UsersApiServlet.findOrCreateRole(db, "new").getRolename());
    }
}
