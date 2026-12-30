/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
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

package org.apache.tomcat.jdbc.pool.interceptor;

import org.junit.jupiter.api.Nested;

/**
 * Thematic grouping of the StatementCache tests.
 * <p>Each nested class extends the former standalone test class, so all
 * test methods, assertions and fixtures are preserved.</p>
 */
class TestStatementCache {

    @Nested
    class StatementCacheAbandonedPool extends StatementCacheAbandonedPoolBase {
    }

    @Nested
    class StatementCacheCloseAfterDisposal extends StatementCacheCloseAfterDisposalBase {
    }

    @Nested
    class StatementCacheInterceptorOrder extends StatementCacheInterceptorOrderBase {
    }

    @Nested
    class StatementCacheJmxCacheSize extends StatementCacheJmxCacheSizeBase {
    }

    @Nested
    class StatementCacheKeySnapshot extends StatementCacheKeySnapshotBase {
    }

    @Nested
    class StatementCacheLostRemovalRace extends StatementCacheLostRemovalRaceBase {
    }

    @Nested
    class StatementCachePurgeCloseFailure extends StatementCachePurgeCloseFailureBase {
    }

    @Nested
    class StatementCacheRacingClose extends StatementCacheRacingCloseBase {
    }

    @Nested
    class StatementCacheConcurrentClose extends StatementCacheConcurrentCloseBase {
    }

    @Nested
    class StatementCacheRacingPark extends StatementCacheRacingParkBase {
    }

    @Nested
    class StatementCacheReconnect extends StatementCacheReconnectBase {
    }

    @Nested
    class StatementCacheRecycleFailure extends StatementCacheRecycleFailureBase {
    }

    @Nested
    class StatementCacheReuse extends StatementCacheReuseBase {
    }

    @Nested
    class StatementCacheStaleEntryResurrection extends StatementCacheStaleEntryResurrectionBase {
    }

    @Nested
    class StatementCacheStatementFinalizerOrder extends StatementCacheStatementFinalizerOrderBase {
    }

}