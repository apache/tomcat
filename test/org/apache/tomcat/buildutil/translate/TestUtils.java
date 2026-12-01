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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class TestUtils {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testFormatValue01() {
        // Import from POE
        Assert.assertEquals("line1\\n\\\nline2\\n\\\nline3", Utils.formatValueImport("line1\nline2\nline3"));
    }

    @Test
    public void testFormatValue02() {
        // Import from POE
        Assert.assertEquals("\\n\\\nline2\\n\\\nline3", Utils.formatValueImport(Utils.PADDING + "\nline2\nline3"));
    }

    @Test
    public void testFormatValue03() {
        // Import from POE
        Assert.assertEquals("line1\\n\\\n\\tline2\\n\\\n\\tline3", Utils.formatValueImport("line1\n\tline2\n\tline3"));
    }

    @Test
    public void testFormatValue04() {
        // Export from Tomcat
        Assert.assertEquals("line1\\n\\\nline2\\n\\\nline3", Utils.formatValueExport("line1\nline2\nline3"));
    }

    @Test
    public void testFormatValue05() {
        // Export from Tomcat
        Assert.assertEquals(Utils.PADDING + "\\n\\\nline2\\n\\\nline3", Utils.formatValueExport("\nline2\nline3"));
    }

    @Test
    public void testFormatValue06() {
        // Export from Tomcat
        Assert.assertEquals("line1\\n\\\n\\tline2\\n\\\n\\tline3", Utils.formatValueExport("line1\n\tline2\n\tline3"));
    }

    @Test
    public void testFormatValueBackslash() {
        // A backslash in a value must be escaped else it is read as the start of an escape sequence
        Assert.assertEquals("a\\\\b", Utils.formatValueExport("a\\b"));
        Assert.assertEquals("a\\\\b", Utils.formatValueImport("a\\b"));
    }

    @Test
    public void testFormatValueBackslashU() {
        // A backslash followed by 'u' and four characters that are not hex digits is not a valid unicode escape. It
        // must be escaped so it is read back as that text.
        Assert.assertEquals("\\\\uXXXX", Utils.formatValueExport("\\uXXXX"));
        Assert.assertEquals("\\\\uXXXX", Utils.formatValueImport("\\uXXXX"));
    }

    @Test
    public void testFormatValueBackslashAndOtherEscaping() {
        // The backslashes added when escaping line-breaks, tabs and leading spaces must not be escaped again
        Assert.assertEquals("a\\\\b\\n\\\n\\tc", Utils.formatValueExport("a\\b\n\tc"));
        Assert.assertEquals("\\ a\\\\", Utils.formatValueExport(" a\\"));
    }

    @Test
    public void testRoundTripValues() throws IOException {
        String[] values = new String[] {
                "plain", "\\", "\\\\", "\\uXXXX", "\\u0041", "\\u'{'X...X'}'",
                "The supported escape sequences are \\\\, \\uXXXX and \\u'{'X...X'}'",
                "C:\\temp\\new", "trailing\\", "\\\nafter", "back\\\nslash then newline",
                " leading space", "\tleading tab", "line1\nline2", "\nstarts with newline",
                "ends with newline\n", "mix \\ \n \t \\n \\t", "caf\u00e9 \u4e2d\u6587" };
        for (String value : values) {
            doTestRoundTrip(value);
        }
    }

    @Test
    public void testRoundTripExistingStrings() throws IOException {
        // Every string in Tomcat's property files must survive being exported, loaded, imported and loaded again
        File root = new File(".");
        Map<String,Properties> translations = new HashMap<>();
        for (String dir : Constants.SEARCH_DIRS) {
            Utils.processDirectory(root, new File(dir), translations);
        }
        Assert.assertFalse(translations.isEmpty());

        File exportDir = temp.newFolder();
        for (Map.Entry<String,Properties> entry : translations.entrySet()) {
            String language = entry.getKey();
            Properties original = entry.getValue();

            Utils.export(language, original, exportDir);
            Properties exported =
                    Utils.load(new File(exportDir, Constants.L10N_PREFIX + language + Constants.L10N_SUFFIX));

            // What Tomcat's files would contain after import
            File imported = temp.newFile();
            StringBuilder content = new StringBuilder();
            for (Object key : exported.keySet()) {
                content.append(key).append('=').append(Utils.formatValueImport(exported.getProperty((String) key)))
                        .append('\n');
            }
            Files.write(imported.toPath(), content.toString().getBytes(StandardCharsets.UTF_8));
            Properties reloaded = Utils.load(imported);

            Assert.assertEquals(language, original.keySet(), reloaded.keySet());
            for (Object key : original.keySet()) {
                Assert.assertEquals(language + " : " + key, original.getProperty((String) key),
                        reloaded.getProperty((String) key));
            }
        }
    }

    @Test
    public void testImportReproducesExistingEscapedBackslashes() throws IOException {
        // The value contains backslashes. Importing it must give the text that is in the file so that exporting and
        // importing does not change the file.
        File f = new File("java/org/apache/catalina/realm/LocalStrings.properties");
        String key = "lockOutRealm.invalidEscape";
        String prefix = key + "=";
        String line = null;
        for (String candidate : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
            if (candidate.startsWith(prefix)) {
                line = candidate;
            }
        }
        Assert.assertNotNull(line);

        String value = Utils.load(f).getProperty(key);
        Assert.assertTrue(value, value.contains("\\"));
        Assert.assertEquals(line.substring(prefix.length()), Utils.formatValueImport(value));
    }

    /*
     * Follows a value from Tomcat to POEditor and back using the same code as the export and import tools. The value is
     * written to the export file, the export file is loaded (as it is when importing), the value is formatted for
     * writing to one of Tomcat's files and, finally, that file is loaded.
     */
    private void doTestRoundTrip(String value) throws IOException {
        Properties translation = new Properties();
        translation.setProperty("key", value);

        File exportDir = temp.newFolder();
        Utils.export("", translation, exportDir);
        Properties exported = Utils.load(new File(exportDir, Constants.L10N_PREFIX + Constants.L10N_SUFFIX));

        File imported = temp.newFile();
        String line = "key=" + Utils.formatValueImport(exported.getProperty("key")) + "\n";
        Files.write(imported.toPath(), line.getBytes(StandardCharsets.UTF_8));

        Assert.assertEquals(value, Utils.load(imported).getProperty("key"));
    }

    @Test
    public void testLoadValid() throws IOException {
        File f = temp.newFile("valid.properties");
        Files.write(f.toPath(), "key=caf\u00e9\n".getBytes(StandardCharsets.UTF_8));
        Properties props = Utils.load(f);
        Assert.assertEquals("caf\u00e9", props.getProperty("key"));
    }

    @Test
    public void testLoadInvalidUtf8() throws IOException {
        File f = temp.newFile("invalid-utf8.properties");
        Files.write(f.toPath(), new byte[] { 'k', '=', (byte) 0xC3, (byte) 0x28, '\n' });
        try {
            Utils.load(f);
            Assert.fail("Invalid UTF-8 was accepted");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("invalid-utf8.properties"));
        }
    }

    @Test
    public void testLoadMalformedEscape() throws IOException {
        File f = temp.newFile("bad-escape.properties");
        Files.write(f.toPath(), "key=\\u12\n".getBytes(StandardCharsets.UTF_8));
        try {
            Utils.load(f);
            Assert.fail("The malformed escape was accepted");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("bad-escape.properties"));
            Assert.assertTrue(e.getCause() instanceof IllegalArgumentException);
        }
    }
}
