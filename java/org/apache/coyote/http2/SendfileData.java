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
package org.apache.coyote.http2;

import java.nio.MappedByteBuffer;
import java.nio.file.Path;

class SendfileData {
    Path path;
    Stream stream;
    // The processor that owns this sendfile operation. It performs the stream clean-up when the write completes.
    StreamProcessor processor;
    // Set once the sendfile operation has finished: the final write completed and END_STREAM was sent, or the
    // operation was abandoned (the stream was reset or a write failed)
    volatile boolean complete;
    // Set if a write failed. The write may not have released everything it used so the request and response must not be
    // re-used.
    volatile boolean failed;
    // Note: a mapped buffer is a special construct with an underlying file
    // that doesn't need to be closed
    MappedByteBuffer mappedBuffer;
    long left;
    int streamReservation;
    int connectionReservation;
    long pos;
    long end;
}