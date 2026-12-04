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
package jakarta.servlet.http;

import java.util.Collection;

import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/*
 * Tests every combination of invalid and valid write counts for one IO mode and response buffer size. The Tomcat
 * instance is shared between tests but the full grid is split across several classes so that they can run in parallel.
 */
@RunWith(Parameterized.class)
public class TestHttpServletDoHeadSyncBuffer16384 extends HttpServletDoHeadHttp11BaseTest {

    @Parameterized.Parameters(name = "{index}: {0} {1} {2} {3} {4} {5} {6} {7} {8}")
    public static Collection<Object[]> parameters() {
        return parameters(COUNTS, COUNTS, false, 16384);
    }
}
