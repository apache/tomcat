/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.websocket.pojo;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;

import javax.naming.NamingException;

import jakarta.websocket.DecodeException;
import jakarta.websocket.Decoder;
import jakarta.websocket.Decoder.Binary;
import jakarta.websocket.Decoder.BinaryStream;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;

import org.apache.tomcat.util.res.StringManager;

/**
 * ByteBuffer specific concrete implementation for handling whole messages.
 */
public class PojoMessageHandlerWholeBinary extends PojoMessageHandlerWholeBase<ByteBuffer> {

    private static final StringManager sm = StringManager.getManager(PojoMessageHandlerWholeBinary.class);

    private final boolean isForInputStream;
    private final boolean decoderRequired;

    /**
     * Create a whole binary message handler.
     *
     * @param pojo            POJO instance
     * @param method          Method to invoke
     * @param session         WebSocket session
     * @param config          Endpoint configuration
     * @param decoderClazzes  List of decoder classes
     * @param params          Pre-populated parameter array
     * @param indexPayload    Index of the payload parameter
     * @param convert         Convert the message before passing to the method
     * @param indexSession    Index of the session parameter
     * @param isForInputStream True if the payload is an InputStream
     * @param maxMessageSize  Maximum message size
     */
    public PojoMessageHandlerWholeBinary(Object pojo, Method method, Session session, EndpointConfig config,
            List<Class<? extends Decoder>> decoderClazzes, Object[] params, int indexPayload, boolean convert,
            int indexSession, boolean isForInputStream, long maxMessageSize) {
        this(pojo, method, session, config, decoderClazzes, params, indexPayload, convert, indexSession,
                isForInputStream, maxMessageSize, false);
    }


    /**
     * Create a whole binary message handler.
     *
     * @param pojo            POJO instance
     * @param method          Method to invoke
     * @param session         WebSocket session
     * @param config          Endpoint configuration
     * @param decoderClazzes  List of decoder classes
     * @param params          Pre-populated parameter array
     * @param indexPayload    Index of the payload parameter
     * @param convert         Convert the message before passing to the method
     * @param indexSession    Index of the session parameter
     * @param isForInputStream True if the payload is an InputStream
     * @param maxMessageSize  Maximum message size
     * @param decoderRequired {@code true} if the method can only be passed a message produced by a decoder
     */
    public PojoMessageHandlerWholeBinary(Object pojo, Method method, Session session, EndpointConfig config,
            List<Class<? extends Decoder>> decoderClazzes, Object[] params, int indexPayload, boolean convert,
            int indexSession, boolean isForInputStream, long maxMessageSize, boolean decoderRequired) {
        super(pojo, method, session, params, indexPayload, convert, indexSession, maxMessageSize);
        this.decoderRequired = decoderRequired;

        // Update binary text size handled by session
        if (maxMessageSize > -1 && maxMessageSize > session.getMaxBinaryMessageBufferSize()) {
            if (maxMessageSize > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(sm.getString("pojoMessageHandlerWhole.maxBufferSize"));
            }
            session.setMaxBinaryMessageBufferSize((int) maxMessageSize);
        }

        try {
            if (decoderClazzes != null) {
                for (Class<? extends Decoder> decoderClazz : decoderClazzes) {
                    if (Binary.class.isAssignableFrom(decoderClazz)) {
                        Binary<?> decoder = (Binary<?>) createDecoderInstance(decoderClazz);
                        decoder.init(config);
                        decoders.add(decoder);
                    } else if (BinaryStream.class.isAssignableFrom(decoderClazz)) {
                        BinaryStream<?> decoder = (BinaryStream<?>) createDecoderInstance(decoderClazz);
                        decoder.init(config);
                        decoders.add(decoder);
                    } else {
                        // Text decoder - ignore it
                    }
                }
            }
        } catch (ReflectiveOperationException | NamingException e) {
            throw new IllegalArgumentException(e);
        }
        this.isForInputStream = isForInputStream;
    }


    @Override
    protected Object decode(ByteBuffer message) throws DecodeException {
        Object result = null;
        for (Decoder decoder : decoders) {
            if (decoder instanceof Binary) {
                if (((Binary<?>) decoder).willDecode(message)) {
                    result = ((Binary<?>) decoder).decode(message);
                    break;
                }
            } else {
                byte[] array = new byte[message.limit() - message.position()];
                message.get(array);
                ByteArrayInputStream bais = new ByteArrayInputStream(array);
                try {
                    result = ((BinaryStream<?>) decoder).decode(bais);
                    break;
                } catch (IOException ioe) {
                    throw new DecodeException(message, sm.getString("pojoMessageHandlerWhole.decodeIoFail"), ioe);
                }
            }
        }
        if (result == null && decoderRequired) {
            // The message cannot be passed to the method as is
            throw new DecodeException(message, sm.getString("pojoMessageHandlerWhole.noDecoder"));
        }
        return result;
    }


    @Override
    protected Object convert(ByteBuffer message) {
        byte[] array = new byte[message.remaining()];
        message.get(array);
        if (isForInputStream) {
            return new ByteArrayInputStream(array);
        } else {
            return array;
        }
    }
}
