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

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

import org.apache.tomcat.util.buf.UDecoder;

/**
 * Representation of an error page element for a web application, as represented in a <code>&lt;error-page&gt;</code>
 * element in the deployment descriptor.
 */
@SuppressWarnings("deprecation")
public class ErrorPage extends XmlEncodingBase implements Serializable {

    /**
     * Default constructor for ErrorPage.
     */
    public ErrorPage() {
        // NO-OP
    }

    @Serial
    private static final long serialVersionUID = 2L;


    // ----------------------------------------------------- Instance Variables

    /**
     * The error (status) code for which this error page is active. Note that status code 0 is used for the default
     * error page.
     */
    private int errorCode = 0;


    /**
     * The exception type for which this error page is active.
     */
    private String exceptionType = null;


    /**
     * The context-relative location to handle this error or exception.
     */
    private String location = null;


    // ------------------------------------------------------------- Properties


    /**
     * Returns the error code for which this error page is active.
     *
     * @return the error code
     */
    public int getErrorCode() {
        return this.errorCode;
    }


    /**
     * Set the error code.
     *
     * @param errorCode The new error code
     */
    public void setErrorCode(int errorCode) {
        this.errorCode = errorCode;
    }


    /**
     * Set the error code, parsing the provided string value.
     *
     * @param errorCode The new error code
     */
    public void setErrorCode(String errorCode) {

        try {
            this.errorCode = Integer.parseInt(errorCode);
        } catch (NumberFormatException nfe) {
            throw new IllegalArgumentException(nfe);
        }
    }


    /**
     * Returns the exception type for which this error page is active.
     *
     * @return the fully qualified exception type name, or {@code null} if none
     */
    public String getExceptionType() {
        return this.exceptionType;
    }


    /**
     * Set the exception type.
     *
     * @param exceptionType The new exception type
     */
    public void setExceptionType(String exceptionType) {
        this.exceptionType = exceptionType;
    }


    /**
     * Returns the context-relative location to handle this error or exception.
     *
     * @return the location
     */
    public String getLocation() {
        return this.location;
    }


    /**
     * Set the location.
     *
     * @param location The new location
     */
    public void setLocation(String location) {
        this.location = UDecoder.URLDecode(location, getCharset());
    }


    /**
     * Set the already URL decoded location.
     *
     * @param location The new location
     *
     * @deprecated This method will be removed in Tomcat 12
     */
    @Deprecated
    public void setLocationDecoded(String location) {
        this.location = location;
    }


    // --------------------------------------------------------- Public Methods


    /**
     * Render a String representation of this object.
     */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ErrorPage[");
        if (exceptionType == null) {
            sb.append("errorCode=");
            sb.append(errorCode);
        } else {
            sb.append("exceptionType=");
            sb.append(exceptionType);
        }
        sb.append(", location=");
        sb.append(location);
        sb.append(']');
        return sb.toString();
    }

    /**
     * Returns the name of this error page, which is either the exception type or
     * the error code.
     *
     * @return the error page name
     */
    public String getName() {
        return Objects.requireNonNullElseGet(exceptionType, () -> Integer.toString(errorCode));
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + errorCode;
        result = prime * result + ((exceptionType == null) ? 0 : exceptionType.hashCode());
        result = prime * result + ((location == null) ? 0 : location.hashCode());
        return result;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        ErrorPage other = (ErrorPage) obj;
        if (errorCode != other.errorCode) {
            return false;
        }
        if (exceptionType == null) {
            if (other.exceptionType != null) {
                return false;
            }
        } else if (!exceptionType.equals(other.exceptionType)) {
            return false;
        }
        if (location == null) {
            if (other.location != null) {
                return false;
            }
        } else if (!location.equals(other.location)) {
            return false;
        }
        return true;
    }

}
