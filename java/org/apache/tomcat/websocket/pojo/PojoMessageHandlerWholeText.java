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

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.util.List;

import javax.naming.NamingException;

import jakarta.websocket.DecodeException;
import jakarta.websocket.Decoder;
import jakarta.websocket.Decoder.Text;
import jakarta.websocket.Decoder.TextStream;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;

import org.apache.tomcat.util.res.StringManager;
import org.apache.tomcat.websocket.Util;


/**
 * Text specific concrete implementation for handling whole messages.
 */
public class PojoMessageHandlerWholeText extends PojoMessageHandlerWholeBase<String> {

    private static final StringManager sm = StringManager.getManager(PojoMessageHandlerWholeText.class);

    private final Class<?> primitiveType;
    private final boolean decoderRequired;

    /**
     * Create a whole text message handler.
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
     * @param maxMessageSize  Maximum message size
     */
    public PojoMessageHandlerWholeText(Object pojo, Method method, Session session, EndpointConfig config,
            List<Class<? extends Decoder>> decoderClazzes, Object[] params, int indexPayload, boolean convert,
            int indexSession, long maxMessageSize) {
        this(pojo, method, session, config, decoderClazzes, params, indexPayload, convert, indexSession,
                maxMessageSize, false);
    }


    /**
     * Create a whole text message handler.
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
     * @param maxMessageSize  Maximum message size
     * @param decoderRequired {@code true} if the method can only be passed a message produced by a decoder
     */
    public PojoMessageHandlerWholeText(Object pojo, Method method, Session session, EndpointConfig config,
            List<Class<? extends Decoder>> decoderClazzes, Object[] params, int indexPayload, boolean convert,
            int indexSession, long maxMessageSize, boolean decoderRequired) {
        super(pojo, method, session, params, indexPayload, convert, indexSession, maxMessageSize);
        this.decoderRequired = decoderRequired;

        // Update max text size handled by session
        if (maxMessageSize > -1 && maxMessageSize > session.getMaxTextMessageBufferSize()) {
            if (maxMessageSize > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(sm.getString("pojoMessageHandlerWhole.maxBufferSize"));
            }
            session.setMaxTextMessageBufferSize((int) maxMessageSize);
        }

        // Check for primitives
        Class<?> type = method.getParameterTypes()[indexPayload];
        if (Util.isPrimitive(type)) {
            primitiveType = type;
            return;
        } else {
            primitiveType = null;
        }

        try {
            if (decoderClazzes != null) {
                for (Class<? extends Decoder> decoderClazz : decoderClazzes) {
                    if (Text.class.isAssignableFrom(decoderClazz)) {
                        Text<?> decoder = (Text<?>) createDecoderInstance(decoderClazz);
                        decoder.init(config);
                        decoders.add(decoder);
                    } else if (TextStream.class.isAssignableFrom(decoderClazz)) {
                        TextStream<?> decoder = (TextStream<?>) createDecoderInstance(decoderClazz);
                        decoder.init(config);
                        decoders.add(decoder);
                    } else {
                        // Binary decoder - ignore it
                    }
                }
            }
        } catch (ReflectiveOperationException | NamingException e) {
            throw new IllegalArgumentException(e);
        }
    }


    @Override
    protected Object decode(String message) throws DecodeException {
        // Handle primitives
        if (primitiveType != null) {
            try {
                return Util.coerceToType(primitiveType, message);
            } catch (Exception e) {
                throw new DecodeException(message,
                        sm.getString("pojoMessageHandlerWhole.decodePrimitiveFail", message,
                                primitiveType.getName()), e);
            }
        }
        // Handle full decoders
        Object result = null;
        for (Decoder decoder : decoders) {
            if (decoder instanceof Text) {
                if (((Text<?>) decoder).willDecode(message)) {
                    result = ((Text<?>) decoder).decode(message);
                    break;
                }
            } else {
                StringReader r = new StringReader(message);
                try {
                    result = ((TextStream<?>) decoder).decode(r);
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
    protected Object convert(String message) {
        return new StringReader(message);
    }
}
