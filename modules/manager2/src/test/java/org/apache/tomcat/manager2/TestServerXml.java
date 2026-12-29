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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;

/**
 * The text of {@code server.xml}: its encoding and its line ends, and what Tomcat could not start with.
 */
public class TestServerXml {

    private static final String VALVE = "<Valve className='org.apache.catalina.valves.AccessLogValve'/>";


    private static void check(String text) throws Exception {
        String content = ServerXml.forFile(text, new byte[0]);
        ServerXml.check(content.getBytes(ServerXml.encodingOf(content)), name -> name.startsWith("org.apache."));
    }


    private static void assertProblem(int line, String part, String text) throws Exception {
        try {
            check(text);
        } catch (ServerXml.Problem e) {
            Assert.assertEquals(e.getMessage(), line, e.getLine());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains(part));
            return;
        }
        Assert.fail("Taken: " + text);
    }


    @Test
    public void testWhatTomcatStartsWith() throws Exception {
        check("<?xml version='1.0' encoding='UTF-8'?>\n<!-- a comment -->\n<Server port='8005'>" + VALVE + "</Server>");
        check("<Server/>");
        // A class that a property names is known when Tomcat starts, and an optional listener can be missing.
        check("<Server><Valve className='${my.valve}'/></Server>");
        check("<Server><Listener className='com.example.None' optional='true'/></Server>");
        // An element that has a usual class, or that Tomcat does not know
        check("<Server><Service><Engine/></Service><Something/></Server>");
        // Parts in other files are not fetched. Tomcat does that when it starts.
        check("<!DOCTYPE Server [<!ENTITY hosts SYSTEM 'file:///does/not/exist.xml'>]>\n<Server>&hosts;</Server>");
        check("<!DOCTYPE Server SYSTEM 'http://localhost:1/none.dtd'>\n<Server/>");
    }


    @Test
    public void testWhatTomcatDoesNotStartWith() throws Exception {
        assertProblem(1, "", "");
        assertProblem(1, "", "port=8080");
        assertProblem(3, "Service", "<Server>\n<Service>\n</Server>");
        assertProblem(2, "[web-app]", "<!-- 1 -->\n<web-app/>");
        assertProblem(2, "[com.example.None]", "<Server>\n<Valve className='com.example.None'/></Server>");
        assertProblem(2, "[com.example.None]",
                "<Server>\n<Valve className='com.example.None' optional='true'/></Server>");
        assertProblem(1, "[com.example.None]", "<Server className='com.example.None'/>");
        assertProblem(3, "[Realm]", "<Server>\n\n<Realm/></Server>");
        assertProblem(1, "[Listener]", "<Server><Listener optional='true'/></Server>");
        assertProblem(1, "", "<?xml version='1.0' encoding='none-such'?><Server/>");
    }


    @Test
    public void testEncoding() throws Exception {
        String latin = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<Server>\n<!-- caf\u00E9 -->\n</Server>";
        Assert.assertEquals(latin, ServerXml.text(latin.getBytes(StandardCharsets.ISO_8859_1)));
        Assert.assertEquals(StandardCharsets.ISO_8859_1, ServerXml.encodingOf(latin));
        check(latin);
        assertProblem(3, "\u20AC", latin.replace("caf\u00E9", "\u20AC"));
        assertProblem(3, "\uD83D\uDE00", latin.replace("caf\u00E9", "\uD83D\uDE00"));

        String plain = "<Server><!-- \u20AC \uD83D\uDE00 --></Server>";
        Assert.assertEquals(plain, ServerXml.text(plain.getBytes(StandardCharsets.UTF_8)));
        check(plain);
        // The mark that some editors put at the start of a file stays there.
        String marked = "\uFEFF<?xml version='1.0' encoding='UTF-8'?><Server/>";
        Assert.assertEquals(marked, ServerXml.text(marked.getBytes(StandardCharsets.UTF_8)));
        check(marked);
        String wide = "<?xml version='1.0' encoding='UTF-16'?><Server/>";
        for (String name : new String[] { "UTF-16", "x-UTF-16LE-BOM" }) {
            Assert.assertEquals(wide, ServerXml.text(wide.getBytes(Charset.forName(name))));
        }
        check(wide);
    }


    @Test
    public void testLineEnds() throws Exception {
        byte[] windows = "<Server>\r\n</Server>\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] unix = "<Server>\n</Server>\n".getBytes(StandardCharsets.UTF_8);
        Assert.assertEquals("<Server>\r\n\r\n</Server>", ServerXml.forFile("<Server>\n\n</Server>", windows));
        Assert.assertEquals("<Server>\r\n</Server>", ServerXml.forFile("<Server>\r\n</Server>", windows));
        Assert.assertEquals("<Server>\n\n</Server>", ServerXml.forFile("<Server>\n\n</Server>", unix));
    }
}
