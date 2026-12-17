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
package org.apache.catalina.ssi;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

import org.apache.catalina.util.IOTools;
import org.apache.tomcat.util.res.StringManager;

/**
 * Implements the Server-side #exec command.
 */
public class SSIExec implements SSICommand {
    private static final StringManager sm = StringManager.getManager(SSIExec.class);

    /**
     * Default constructor.
     */
    public SSIExec() {
    }
    /**
     * Helper instance for processing CGI includes.
     */
    protected final SSIInclude ssiInclude = new SSIInclude();
    /**
     * Size of the buffer used for reading command output.
     */
    protected static final int BUFFER_SIZE = 1024;


    /**
     * Processes the exec directive to run CGI scripts or system commands.
     */
    @Override
    public long process(SSIMediator ssiMediator, String commandName, String[] paramNames, String[] paramValues,
            PrintWriter writer) {
        long lastModified = 0;
        if (paramNames.length == 0 || paramValues.length == 0) {
            return 0;
        }
        String configErrMsg = ssiMediator.getConfigErrMsg();
        String paramName = paramNames[0];
        String paramValue = paramValues[0];
        if (paramName.equalsIgnoreCase("cgi")) {
            String substitutedValue = ssiMediator.substituteVariables(paramValue);
            lastModified = ssiInclude.process(ssiMediator, "include", new String[] { "virtual" },
                    new String[] { substitutedValue }, writer);
        } else if (paramName.equalsIgnoreCase("cmd")) {
            boolean foundProgram = false;
            try {
                Runtime rt = Runtime.getRuntime();
                String[] cmdArray = parseCommand(ssiMediator, paramValue);
                if (cmdArray.length == 0) {
                    throw new IOException(sm.getString("ssiExec.noCommand"));
                }
                Process proc = rt.exec(cmdArray);
                foundProgram = true;
                char[] buf = new char[BUFFER_SIZE];
                try {
                    try (BufferedReader stdOutReader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                            BufferedReader stdErrReader = new BufferedReader(
                                    new InputStreamReader(proc.getErrorStream()))) {
                        // We don't spawn a thread here, since this is costly. stderr would be usually written
                        // right away and the amount written would be small
                        IOTools.flow(stdOutReader, writer, buf);
                        IOTools.flow(stdErrReader, writer, buf);
                    }
                    proc.waitFor();
                } finally {
                    proc.destroy();
                }
                lastModified = System.currentTimeMillis();
            } catch (InterruptedException e) {
                // Restore the interrupt status so that the enclosing container
                // thread can continue its shutdown processing
                Thread.currentThread().interrupt();
                ssiMediator.log(sm.getString("ssiExec.executeFailed", paramValue), e);
                writer.write(configErrMsg);
            } catch (IOException ioe) {
                if (!foundProgram) {
                    // Apache doesn't output an error message if it can't find
                    // a program
                }
                ssiMediator.log(sm.getString("ssiExec.executeFailed", paramValue), ioe);
            }
        }
        return lastModified;
    }


    /**
     * Splits the value of a <code>cmd</code> parameter into the command and its arguments. The value is split into
     * tokens, using whitespace as the separator and honouring single and double quotes, before any variables are
     * substituted. Variables are then substituted in each token individually. This ensures that the value of a
     * variable, which may be controlled by the client, can not add to, remove or alter the arguments written in the
     * directive.
     *
     * @param ssiMediator The mediator used to substitute variables
     * @param value       The unprocessed value of the <code>cmd</code> parameter
     *
     * @return The command and its arguments
     */
    static String[] parseCommand(SSIMediator ssiMediator, String value) {
        ArrayList<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inDoubleQuote = false;
        boolean inSingleQuote = false;
        for (int j = 0; j < value.length(); j++) {
            char c = value.charAt(j);
            if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (Character.isWhitespace(c) && !inDoubleQuote && !inSingleQuote) {
                addToken(ssiMediator, tokens, current);
            } else {
                current.append(c);
            }
        }
        addToken(ssiMediator, tokens, current);
        return tokens.toArray(new String[0]);
    }


    /*
     * Substitutes the variables in the current token and, unless the result is empty, adds it to the list of tokens.
     * The current token is then cleared.
     */
    private static void addToken(SSIMediator ssiMediator, List<String> tokens, StringBuilder current) {
        if (current.length() > 0) {
            String token = ssiMediator.substituteVariables(current.toString());
            if (!token.isEmpty()) {
                tokens.add(token);
            }
            current.setLength(0);
        }
    }
}
