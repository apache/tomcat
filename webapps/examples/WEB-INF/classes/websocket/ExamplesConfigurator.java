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
package websocket;

import java.net.URI;
import java.net.URISyntaxException;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.websocket.server.ServerEndpointConfig;

/**
 * Configurator shared by the example WebSocket endpoints. The default configurator accepts any Origin header which
 * would allow a web page served from any site to connect to the examples from a user's browser. This configurator
 * only accepts requests with no Origin header (non-browser clients) or with an Origin that has the same host and port
 * as the Host header of the request, which is what the example pages use.
 * <p>
 * {@link ServerEndpointConfig.Configurator#checkOrigin(String)} is not passed the request so the Host header is made
 * available via {@link RequestListener} which must be configured for the web application.
 */
public class ExamplesConfigurator extends ServerEndpointConfig.Configurator {

    private static final ThreadLocal<String> HOST = new ThreadLocal<>();


    @Override
    public boolean checkOrigin(String originHeaderValue) {
        return isOriginAllowed(originHeaderValue, HOST.get());
    }


    public static boolean isOriginAllowed(String origin, String host) {
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        if (host == null) {
            return false;
        }
        try {
            URI uri = new URI(origin);
            if (uri.getUserInfo() != null || uri.getAuthority() == null) {
                return false;
            }
            return uri.getAuthority().equalsIgnoreCase(host);
        } catch (URISyntaxException e) {
            return false;
        }
    }


    /**
     * Makes the Host header of the current request available to the configurator for the duration of the request.
     */
    public static class RequestListener implements ServletRequestListener {

        @Override
        public void requestInitialized(ServletRequestEvent sre) {
            ServletRequest request = sre.getServletRequest();
            if (request instanceof HttpServletRequest) {
                HOST.set(((HttpServletRequest) request).getHeader("Host"));
            }
        }

        @Override
        public void requestDestroyed(ServletRequestEvent sre) {
            HOST.remove();
        }
    }
}
