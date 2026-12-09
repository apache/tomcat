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
package org.apache.jasper.compiler;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.concurrent.TimeUnit;

import org.apache.jasper.Constants;
import org.apache.jasper.JasperException;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tools.ant.BuildException;
import org.apache.tools.ant.DefaultLogger;
import org.apache.tools.ant.Project;
import org.apache.tools.ant.taskdefs.Javac;
import org.apache.tools.ant.types.Path;
import org.apache.tools.ant.types.PatternSet;

/**
 * JSP compiler class. This class uses Ant for compiling.
 */
public class AntCompiler extends Compiler {

    private final Log log = LogFactory.getLog(AntCompiler.class); // must not be static

    /**
     * Lock object used to synchronize javac compilation when not forking.
     */
    protected static final Object javacLock = new Object();

    static {
        System.setErr(new SystemLogHandler(System.err));
    }

    // ----------------------------------------------------- Instance Variables

    /**
     * The Ant project used for compilation.
     */
    protected Project project = null;

    /**
     * The Ant build listener that captures compilation output.
     */
    protected JasperAntLogger logger;

    // ------------------------------------------------------------ Constructor

    /**
     * Constructs a new AntCompiler.
     */
    public AntCompiler() {
    }

    /**
     * Returns the Ant project, initializing it if necessary.
     *
     * @return the Ant project
     */
    protected Project getProject() {

        if (project != null) {
            return project;
        }

        // Initializing project
        project = new Project();
        logger = new JasperAntLogger();
        logger.setOutputPrintStream(System.out);
        logger.setErrorPrintStream(System.err);
        logger.setMessageOutputLevel(Project.MSG_INFO);
        project.addBuildListener(logger);
        if (System.getProperty(Constants.CATALINA_HOME_PROP) != null) {
            project.setBasedir(System.getProperty(Constants.CATALINA_HOME_PROP));
        }

        if (options.getCompiler() != null) {
            if (log.isTraceEnabled()) {
                log.trace("Compiler " + options.getCompiler());
            }
            project.setProperty("build.compiler", options.getCompiler());
        }
        project.init();
        return project;
    }

    /**
     * Ant logger that captures compilation output for reporting.
     */
    public static class JasperAntLogger extends DefaultLogger {

        /**
         * Constructs a new JasperAntLogger.
         */
        public JasperAntLogger() {
        }

        /**
         * Buffer that accumulates compilation output.
         */
        protected final StringBuilder reportBuf = new StringBuilder();

        @Override
        protected void printMessage(final String message, final PrintStream stream, final int priority) {
        }

        @Override
        protected void log(String message) {
            reportBuf.append(message);
            reportBuf.append(System.lineSeparator());
        }

        /**
         * Returns and clears the accumulated compilation report.
         *
         * @return the compilation report
         */
        protected String getReport() {
            String report = reportBuf.toString();
            reportBuf.setLength(0);
            return report;
        }
    }

    // --------------------------------------------------------- Public Methods


    @Override
    protected void generateClass(Map<String,SmapStratum> smaps)
            throws FileNotFoundException, JasperException, Exception {

        long t1 = 0;
        if (log.isDebugEnabled()) {
            t1 = System.nanoTime();
        }

        String javaEncoding = ctxt.getOptions().getJavaEncoding();
        String javaFileName = ctxt.getServletJavaFileName();
        String classpath = ctxt.getClassPath();

        StringBuilder errorReport = new StringBuilder();

        StringBuilder info = new StringBuilder();
        info.append("Compile: javaFileName=").append(javaFileName).append("\n");
        info.append("    classpath=").append(classpath).append("\n");

        // Start capturing the System.err output for this thread
        SystemLogHandler.setThread();

        BuildException be = null;
        String errorCapture;
        try {
            // Initializing javac task
            getProject();
            Javac javac = (Javac) project.createTask("javac");

            // Initializing classpath
            Path path = new Path(project);
            path.setPath(System.getProperty("java.class.path"));
            info.append("    cp=").append(System.getProperty("java.class.path")).append("\n");
            StringTokenizer tokenizer = new StringTokenizer(classpath, File.pathSeparator);
            while (tokenizer.hasMoreElements()) {
                String pathElement = tokenizer.nextToken();
                File repository = new File(pathElement);
                path.setLocation(repository);
                info.append("    cp=").append(repository).append("\n");
            }

            if (log.isTraceEnabled()) {
                log.trace("Using classpath: " + System.getProperty("java.class.path") + File.pathSeparator + classpath);
            }

            // Initializing sourcepath
            Path srcPath = new Path(project);
            srcPath.setLocation(options.getScratchDir());

            info.append("    work dir=").append(options.getScratchDir()).append("\n");

            // Initialize and set java extensions
            String exts = System.getProperty("java.ext.dirs");
            if (exts != null) {
                Path extdirs = new Path(project);
                extdirs.setPath(exts);
                javac.setExtdirs(extdirs);
                info.append("    extension dir=").append(exts).append("\n");
            }

        // Add endorsed directories if any are specified and we're forking
        // See Bugzilla 31257
        if (ctxt.getOptions().getFork()) {
            String endorsed = System.getProperty("java.endorsed.dirs");
            if (endorsed != null) {
                Javac.ImplementationSpecificArgument endorsedArg = javac.createCompilerArg();
                endorsedArg.setLine("-J-Djava.endorsed.dirs=" + quotePathList(endorsed));
                info.append("    endorsed dir=" + quotePathList(endorsed) + "\n");
            } else {
                info.append("    no endorsed dirs specified\n");
            }
        }

            // Configure the compiler object
            javac.setEncoding(javaEncoding);
            javac.setClasspath(path);
            javac.setDebug(ctxt.getOptions().getClassDebugInfo());
            javac.setSrcdir(srcPath);
            javac.setTempdir(options.getScratchDir());
            javac.setFork(ctxt.getOptions().getFork());
            info.append("    srcDir=").append(srcPath).append("\n");

            // Set the Java compiler to use
            if (options.getCompiler() != null) {
                javac.setCompiler(options.getCompiler());
                info.append("    compiler=").append(options.getCompiler()).append("\n");
            }

            if (options.getCompilerTargetVM() != null) {
                javac.setTarget(options.getCompilerTargetVM());
                info.append("   compilerTargetVM=").append(options.getCompilerTargetVM()).append("\n");
            }

            if (options.getCompilerSourceVM() != null) {
                javac.setSource(options.getCompilerSourceVM());
                info.append("   compilerSourceVM=").append(options.getCompilerSourceVM()).append("\n");
            }

            // Build includes path
            PatternSet.NameEntry includes = javac.createInclude();

            includes.setName(ctxt.getJavaPath());
            info.append("    include=").append(ctxt.getJavaPath()).append("\n");

            try {
                if (ctxt.getOptions().getFork()) {
                    javac.execute();
                } else {
                    synchronized (javacLock) {
                        javac.execute();
                    }
                }
            } catch (BuildException e) {
                be = e;
                log.error(Localizer.getMessage("jsp.error.javac"), e);
                log.error(Localizer.getMessage("jsp.error.javac.env") + info.toString());
            }

            errorReport.append(logger.getReport());
        } finally {
            // Stop capturing the System.err output for this thread
            errorCapture = SystemLogHandler.unsetThread();
        }

        if (errorCapture != null) {
            errorReport.append(System.lineSeparator());
            errorReport.append(errorCapture);
        }

        // Dispatch any compilation errors before deleting the generated
        // source, so a failure to delete can not mask the real problem
        if (be != null) {
            String errorReportString = errorReport.toString();
            log.error(Localizer.getMessage("jsp.error.compilation", javaFileName, errorReportString));
            JavacErrorDetail[] javacErrors =
                    ErrorDispatcher.parseJavacErrors(errorReportString, javaFileName, pageNodes);
            if (javacErrors != null) {
                errDispatcher.javacError(javacErrors);
            } else {
                errDispatcher.javacError(errorReportString, be);
            }
        }

        if (!ctxt.keepGenerated()) {
            File javaFile = new File(javaFileName);
            if (!javaFile.delete()) {
                throw new JasperException(Localizer.getMessage("jsp.warning.compiler.javafile.delete.fail", javaFile));
            }
        }

        if (log.isDebugEnabled()) {
            long t2 = System.nanoTime();
            log.debug(Localizer.getMessage("jsp.compiled", ctxt.getServletJavaFileName(),
                    Long.valueOf(TimeUnit.NANOSECONDS.toMillis(t2 - t1))));
        }

        logger = null;
        project = null;

        if (ctxt.isPrototypeMode()) {
            return;
        }

        // JSR45 Support
        if (!options.isSmapSuppressed()) {
            SmapUtil.installSmap(smaps);
        }
    }

    private String quotePathList(String list) {
        StringBuilder result = new StringBuilder(list.length() + 10);
        StringTokenizer st = new StringTokenizer(list, File.pathSeparator);
        while (st.hasMoreTokens()) {
            String token = st.nextToken();
            if (token.indexOf(' ') == -1) {
                result.append(token);
            } else {
                result.append('\"');
                result.append(token);
                result.append('\"');
            }
            if (st.hasMoreTokens()) {
                result.append(File.pathSeparatorChar);
            }
        }
        return result.toString();
    }


    /**
     * Handler that captures System.err output for compilation error reporting.
     */
    protected static class SystemLogHandler extends PrintStream {


        // ----------------------------------------------------------- Constructors


        /**
         * Construct the handler to capture the output of the given stream.
         *
         * @param wrapped The wrapped stream
         */
        public SystemLogHandler(PrintStream wrapped) {
            super(wrapped);
            this.wrapped = wrapped;
        }


        // ----------------------------------------------------- Instance Variables


        /**
         * Wrapped PrintStream.
         */
        protected final PrintStream wrapped;


        /**
         * Thread &lt;-&gt; PrintStream associations.
         */
        protected static final ThreadLocal<PrintStream> streams = new ThreadLocal<>();


        /**
         * Thread &lt;-&gt; ByteArrayOutputStream associations.
         */
        protected static final ThreadLocal<ByteArrayOutputStream> data = new ThreadLocal<>();


        // --------------------------------------------------------- Public Methods

        /**
         * Start capturing thread's output.
         */
        public static void setThread() {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            data.set(baos);
            streams.set(new PrintStream(baos));
        }


        /**
         * Stop capturing thread's output and return captured data as a String.
         *
         * @return the captured output
         */
        public static String unsetThread() {
            ByteArrayOutputStream baos = data.get();
            if (baos == null) {
                return null;
            }
            streams.set(null);
            data.set(null);
            return baos.toString();
        }


        // ------------------------------------------------------ Protected Methods


        /**
         * Find PrintStream to which the output must be written to.
         *
         * @return the current stream
         */
        protected PrintStream findStream() {
            PrintStream ps = streams.get();
            if (ps == null) {
                ps = wrapped;
            }
            return ps;
        }


        // ---------------------------------------------------- PrintStream Methods


        @Override
        public void flush() {
            findStream().flush();
        }

        @Override
        public void close() {
            findStream().close();
        }

        @Override
        public boolean checkError() {
            return findStream().checkError();
        }

        @Override
        protected void setError() {
            // findStream().setError();
        }

        @Override
        public void write(int b) {
            findStream().write(b);
        }

        @Override
        public void write(byte[] b) throws IOException {
            findStream().write(b);
        }

        @Override
        public void write(byte[] buf, int off, int len) {
            findStream().write(buf, off, len);
        }

        @Override
        public void print(boolean b) {
            findStream().print(b);
        }

        @Override
        public void print(char c) {
            findStream().print(c);
        }

        @Override
        public void print(int i) {
            findStream().print(i);
        }

        @Override
        public void print(long l) {
            findStream().print(l);
        }

        @Override
        public void print(float f) {
            findStream().print(f);
        }

        @Override
        public void print(double d) {
            findStream().print(d);
        }

        @Override
        public void print(char[] s) {
            findStream().print(s);
        }

        @Override
        public void print(String s) {
            findStream().print(s);
        }

        @Override
        public void print(Object obj) {
            findStream().print(obj);
        }

        @Override
        public void println() {
            findStream().println();
        }

        @Override
        public void println(boolean x) {
            findStream().println(x);
        }

        @Override
        public void println(char x) {
            findStream().println(x);
        }

        @Override
        public void println(int x) {
            findStream().println(x);
        }

        @Override
        public void println(long x) {
            findStream().println(x);
        }

        @Override
        public void println(float x) {
            findStream().println(x);
        }

        @Override
        public void println(double x) {
            findStream().println(x);
        }

        @Override
        public void println(char[] x) {
            findStream().println(x);
        }

        @Override
        public void println(String x) {
            findStream().println(x);
        }

        @Override
        public void println(Object x) {
            findStream().println(x);
        }

    }

}
