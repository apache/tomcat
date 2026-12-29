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
package org.apache.tomcat.manager2;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.startup.LoggingBaseTest;

/**
 * The light and the dark theme of the pages: that the colours of the style sheet can be read in both, and that every
 * page has the theme before it is drawn.
 */
public class TestManager2PageTheme {

    /** A colour of the style sheet: {@code --name: light-dark(#rrggbb, #rrggbb);}. */
    private static final Pattern COLOUR =
            Pattern.compile("(--[a-z0-9-]+):\\s*light-dark\\((#[0-9a-f]{6}),\\s*(#[0-9a-f]{6})\\);");

    /** The least contrast of text (WCAG 2.2, 1.4.3). */
    private static final double TEXT = 4.5;

    /** How much of its own colour the background of a label and of the page that is shown in the menu has. */
    private static final double TINT = 0.13;

    /** The least contrast of what has to be seen to use a control (WCAG 2.2, 1.4.11). */
    private static final double CONTROL = 3;


    @Test
    public void testContrast() throws IOException {
        Map<String,String[]> colours = new HashMap<>();
        Matcher matcher = COLOUR.matcher(read("css/manager2.css"));
        while (matcher.find()) {
            Assert.assertNull("Two values for " + matcher.group(1),
                    colours.put(matcher.group(1), new String[] { matcher.group(2), matcher.group(3) }));
        }

        List<String> tooLow = new ArrayList<>();
        for (String text : new String[] { "--text", "--text-soft", "--text-faint" }) {
            for (String background : new String[] { "--bg", "--bg-card", "--bg-inset", "--bg-hover", "--bg-topbar",
                    "--bg-sidenav" }) {
                check(colours, text, background, TEXT, tooLow);
            }
        }
        for (String state : new String[] { "--ok", "--warn", "--danger", "--info" }) {
            check(colours, state, state + "-soft", TEXT, tooLow);
            check(colours, state, "--bg-card", TEXT, tooLow);
        }
        for (String background : new String[] { "--accent-soft", "--bg", "--bg-card", "--bg-hover" }) {
            check(colours, "--accent-text", background, TEXT, tooLow);
        }
        check(colours, "--primary-text", "--primary", TEXT, tooLow);
        check(colours, "--primary-text", "--primary-hover", TEXT, tooLow);
        for (String background : new String[] { "--bg", "--bg-card", "--bg-inset", "--bg-hover", "--bg-sidenav" }) {
            // The focus ring
            check(colours, "--accent", background, CONTROL, tooLow);
        }
        for (String background : new String[] { "--bg", "--bg-card", "--bg-inset" }) {
            check(colours, "--border-control", background, CONTROL, tooLow);
        }
        // The colours of the pages in the menu and of the labels on the Configuration page
        List<String> tinted = new ArrayList<>(List.of("--accent-text", "--text-soft"));
        colours.keySet().stream().filter(name -> name.startsWith("--page-")).forEach(tinted::add);
        Assert.assertEquals("One colour for each page", 12, tinted.size());
        for (String colour : tinted) {
            for (String below : new String[] { "--bg-sidenav", "--bg-card" }) {
                String[] own = colours.get(colour);
                String background = colour + " tint on " + below;
                colours.put(background, new String[] { mix(own[0], colours.get(below)[0]),
                        mix(own[1], colours.get(below)[1]) });
                check(colours, colour, background, TEXT, tooLow);
            }
        }
        Assert.assertTrue("Too little contrast: " + tooLow, tooLow.isEmpty());
    }


    @Test
    public void testEveryPageHasTheThemeBeforeItIsDrawn() throws IOException {
        for (String page : new String[] { "index.html", "login.html", "error-403.html", "error-404.html" }) {
            String text = read(page);
            // Neither a module nor deferred: both run after the page has been drawn in the other theme.
            int script = text.indexOf("<script src=\"js/theme.js\"></script>");
            Assert.assertTrue("No theme script in " + page, script > 0);
            Assert.assertTrue("Theme script after the head of " + page, script < text.indexOf("</head>"));
            // Its address is relative, so the base element has to come first.
            Assert.assertTrue("Theme script before the base of " + page, script > text.indexOf(Html.BASE_PLACEHOLDER));
        }
    }


    private static void check(Map<String,String[]> colours, String colour, String background, double least,
            List<String> tooLow) {
        for (int theme = 0; theme < 2; theme++) {
            Assert.assertNotNull("No colour " + colour, colours.get(colour));
            Assert.assertNotNull("No colour " + background, colours.get(background));
            double a = luminance(colours.get(colour)[theme]);
            double b = luminance(colours.get(background)[theme]);
            double contrast = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
            if (contrast < least) {
                tooLow.add(colour + " on " + background + (theme == 0 ? " (light): " : " (dark): ") + contrast);
            }
        }
    }


    /** A little of a colour on another one, as {@code color-mix(in srgb, ...)} of the style sheet has it. */
    private static String mix(String colour, String below) {
        StringBuilder result = new StringBuilder("#");
        for (int i = 1; i < 7; i += 2) {
            result.append(String.format("%02x", Long.valueOf(Math.round(
                    TINT * Integer.parseInt(colour.substring(i, i + 2), 16) +
                            (1 - TINT) * Integer.parseInt(below.substring(i, i + 2), 16)))));
        }
        return result.toString();
    }


    /** The relative luminance of a colour, as WCAG 2.2 defines it. */
    private static double luminance(String colour) {
        double[] weight = { 0.2126, 0.7152, 0.0722 };
        double result = 0;
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(colour.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            result += weight[i] * (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return result;
    }


    private static String read(String name) throws IOException {
        File webapp = Manager2WebappTestBase.webappUnderTest(LoggingBaseTest.getBuildDirectory());
        if (webapp.isDirectory()) {
            return Files.readString(new File(webapp, name).toPath(), StandardCharsets.UTF_8);
        }
        try (FileSystem war = FileSystems.newFileSystem(webapp.toPath(), (ClassLoader) null)) {
            Path file = war.getPath("/", name);
            return Files.readString(file, StandardCharsets.UTF_8);
        }
    }
}
