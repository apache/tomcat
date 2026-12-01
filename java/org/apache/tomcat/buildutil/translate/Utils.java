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
package org.apache.tomcat.buildutil.translate;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Utility class for translation operations.
 */
public class Utils {

    private static final Pattern ESCAPE_LEADING_SPACE = Pattern.compile("^( )", Pattern.MULTILINE);

    private static final Set<String> KEYS_WITH_UNNECESSARY_ESCAPING = new HashSet<>();

    // Package private so it is visible to tests
    static final String PADDING = "POEDITOR_EXPORT_PADDING_DO_NOT_DELETE";

    static {
        KEYS_WITH_UNNECESSARY_ESCAPING.add("arrays.malformed.arrays");
        KEYS_WITH_UNNECESSARY_ESCAPING.add("jsp.error.attribute.deferredmix");
        KEYS_WITH_UNNECESSARY_ESCAPING.add("jsp.error.el.template.deferred");
    }


    private Utils() {
        // Utility class. Hide default constructor.
    }


    static String getLanguage(String name) {
        return name.substring(Constants.L10N_PREFIX.length(), name.length() - Constants.L10N_SUFFIX.length());
    }


    /**
     * Loads a properties file that is encoded as UTF-8.
     *
     * @param f The file to load
     *
     * @return The properties in the file
     *
     * @throws IOException if the file cannot be read, is not valid UTF-8 or contains a malformed escape sequence. The
     *                         message of the exception includes the name of the file.
     */
    static Properties load(File f) throws IOException {
        Properties props = new Properties();

        // Report invalid UTF-8 rather than silently replacing it
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);

        try (FileInputStream fis = new FileInputStream(f); Reader r = new InputStreamReader(fis, decoder)) {
            props.load(r);
        } catch (CharacterCodingException | IllegalArgumentException e) {
            throw new IOException("Unable to load [" + f.getPath() + "]: " + e, e);
        }
        return props;
    }


    /*
     * This is the formatting applied when importing values to Tomcat from POE.
     *
     * The values have been read from POE's property files (so the input is the actual value with none of the
     * escaping required to represent that value in a property file) and are being written back out to individual files
     * in Tomcat. The padding for blank lines needs to be removed followed by the common formatting required to convert
     * a property value to the representation of that value in a file.
     */
    static String formatValueImport(String in) {
        String result;

        if (in.startsWith(PADDING)) {
            result = in.substring(PADDING.length());
        } else {
            result = in;
        }

        return formatValueCommon(result);
    }


    /*
     * Values containing "[{n}]" and "'" need to have the "'" escaped as "''". POEditor attempts to do this
     * automatically but does it for any value containing "{" or "}" leading to some unnecessary escaping. This method
     * undoes the unnecessary escaping.
     */
    static String fixUnnecessaryEscaping(String key, String value) {
        if (KEYS_WITH_UNNECESSARY_ESCAPING.contains(key)) {
            return value.replace("''", "'");
        }
        return value;
    }


    /*
     * Common formatting to convert a String value for storage as a value in a property file. Backslashes need to be
     * escaped with a '\' else they are read as the start of an escape sequence when the file is loaded. For example, a
     * value that contains a backslash followed by 'u' and four characters that are not hex digits could not be loaded
     * at all, and a backslash followed by 'n' would be read as a line-break. Values that contain line-breaks need the
     * line-break in the value to be replaced with the correct representation of a line-break in a property file.
     * Leading space needs to be escaped with a '\' and horizontal tabs need to be converted to "\t".
     */
    static String formatValueCommon(String in) {
        // Escape the backslashes that are part of the value. This must be done before the replacements below, which add
        // backslashes that are part of the file syntax (\n, \t and the escape for a leading space) and must not be
        // escaped.
        String result = in.replace("\\", "\\\\");

        result = result.replace("\n", "\\n\\\n");
        if (result.endsWith("\\n\\\n")) {
            result = result.substring(0, result.length() - 2);
        }

        result = ESCAPE_LEADING_SPACE.matcher(result).replaceAll("\\\\$1");

        result = result.replace("\t", "\\t");

        return result;
    }


    static void insertEditInstructions(Writer w) throws IOException {
        w.write(System.lineSeparator());
        w.write("# Do not edit this file directly.");
        w.write(System.lineSeparator());
        w.write("# To edit translations see: https://tomcat.apache.org/getinvolved.html#Translations");
        w.write(System.lineSeparator());
    }
}
