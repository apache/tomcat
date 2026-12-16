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
package org.apache.jasper.servlet;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.servlet.RequestDispatcher;
import javax.servlet.Servlet;
import javax.servlet.ServletConfig;
import javax.servlet.ServletContext;
import javax.servlet.ServletException;
import javax.servlet.SingleThreadModel;
import javax.servlet.UnavailableException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.jsp.tagext.TagInfo;

import org.apache.jasper.JasperException;
import org.apache.jasper.JspCompilationContext;
import org.apache.jasper.Options;
import org.apache.jasper.compiler.JavacErrorDetail;
import org.apache.jasper.compiler.JspRuntimeContext;
import org.apache.jasper.compiler.Localizer;
import org.apache.jasper.compiler.SmapInput;
import org.apache.jasper.compiler.SmapStratum;
import org.apache.jasper.runtime.ExceptionUtils;
import org.apache.jasper.runtime.InstanceManagerFactory;
import org.apache.jasper.runtime.JspSourceDependent;
import org.apache.jasper.util.FastRemovalDequeue;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.InstanceManager;
import org.apache.tomcat.Jar;

/**
 * Holds the per-JSP (or tag file) state for the Jasper JSP engine: manages compilation on first use, reloading, and
 * participation in the JSP unload queue.
 */

@SuppressWarnings("deprecation") // Have to support SingleThreadModel
public class JspServletWrapper {

    private static final Map<String,Long> ALWAYS_OUTDATED_DEPENDENCIES = new HashMap<>();

    static {
        // If this is missing,
        ALWAYS_OUTDATED_DEPENDENCIES.put("/WEB-INF/web.xml", Long.valueOf(-1));
    }

    // Logger
    private final Log log = LogFactory.getLog(JspServletWrapper.class); // must not be static

    private volatile Servlet theServlet;
    private final String jspUri;
    private volatile Class<?> tagHandlerClass;
    private final JspCompilationContext ctxt;
    private long available = 0L;
    private final ServletConfig config;
    private final Options options;
    /*
     * The servlet / tag file needs a compilation check on first access. Use a separate flag (rather than theServlet ==
     * null / tagHandlerClass == null) as it avoids the potentially expensive isOutDated() calls in ctxt.compile() if
     * there are multiple concurrent requests for the servlet / tag before the class has been loaded.
     */
    private volatile boolean mustCompile = true;
    /* Whether the servlet/tag file needs reloading on next access */
    private volatile boolean reload = true;
    private final boolean isTagFile;
    private int tripCount;
    private JasperException compileException;
    /* Timestamp of last time servlet resource was modified */
    private volatile long servletClassLastModifiedTime;
    /* Timestamp of the last modification test, measured with System.nanoTime().
       null means that no test has been performed yet or that the next test has been forced. */
    private volatile Long lastModificationTestNanos = null;
    /* Timestamp of the last usage, measured with System.nanoTime(). */
    private long lastUsageTimeNanos = System.nanoTime();
    // Background unload cycle last observed by this wrapper's queue entry.
    private long lastJspQueueUpdate;
    private FastRemovalDequeue<JspServletWrapper>.Entry unloadHandle;
    private final boolean unloadAllowed;
    private final boolean unloadByCount;
    private final boolean unloadByIdle;

    /**
     * Constructs a JspServletWrapper for JSP pages.
     *
     * @param config The servlet config
     * @param options The options
     * @param jspUri The JSP URI
     * @param rctxt The runtime context
     */
    public JspServletWrapper(ServletConfig config, Options options, String jspUri, JspRuntimeContext rctxt) {

        this.isTagFile = false;
        this.config = config;
        this.options = options;
        this.jspUri = jspUri;
        unloadByCount = options.getMaxLoadedJsps() > 0;
        unloadByIdle = options.getJspIdleTimeout() > 0;
        unloadAllowed = unloadByCount || unloadByIdle;
        ctxt = new JspCompilationContext(jspUri, options, config.getServletContext(), this, rctxt);
    }

    /**
     * Constructs a JspServletWrapper for tag files.
     *
     * @param servletContext The servlet context
     * @param options The options
     * @param tagFilePath The tag file path
     * @param tagInfo The tag info
     * @param rctxt The runtime context
     * @param tagJar The tag JAR
     */
    public JspServletWrapper(ServletContext servletContext, Options options, String tagFilePath, TagInfo tagInfo,
            JspRuntimeContext rctxt, Jar tagJar) {

        this.isTagFile = true;
        this.config = null; // not used
        this.options = options;
        this.jspUri = tagFilePath;
        this.tripCount = 0;
        unloadByCount = options.getMaxLoadedJsps() > 0;
        unloadByIdle = options.getJspIdleTimeout() > 0;
        unloadAllowed = unloadByCount || unloadByIdle;
        ctxt = new JspCompilationContext(jspUri, tagInfo, options, servletContext, this, rctxt, tagJar);
    }

    /**
     * Returns the JSP compilation context.
     *
     * @return the compilation context
     */
    public JspCompilationContext getJspEngineContext() {
        return ctxt;
    }

    /**
     * Sets the reload flag.
     *
     * @param reload The reload flag
     */
    public void setReload(boolean reload) {
        this.reload = reload;
    }

    /**
     * Returns the reload flag.
     *
     * @return the reload flag
     */
    public boolean getReload() {
        return reload;
    }

    private boolean getReloadInternal() {
        return reload && !ctxt.getRuntimeContext().isCompileCheckInProgress();
    }

    /**
     * Gets the servlet, compiling and loading it if necessary.
     *
     * @return the servlet
     * @throws ServletException if an error occurs
     */
    public Servlet getServlet() throws ServletException {
        /*
         * DCL on 'reload' requires that 'reload' be volatile (this also forces a read memory barrier, ensuring the new
         * servlet object is read consistently).
         *
         * When running in non development mode with a checkInterval it is possible (see BZ 62603) for a race condition
         * to cause failures if a Servlet or tag is reloaded while a compile check is running
         */
        if (getReloadInternal() || theServlet == null) {
            synchronized (this) {
                // Synchronizing on jsw enables simultaneous loading
                // of different pages, but not the same page.
                if (getReloadInternal() || theServlet == null) {
                    // This is to maintain the original protocol.
                    destroy();

                    final Servlet servlet;

                    try {
                        InstanceManager instanceManager = InstanceManagerFactory.getInstanceManager(config);
                        servlet = (Servlet) instanceManager.newInstance(ctxt.getFQCN(), ctxt.getJspLoader());
                    } catch (Exception e) {
                        Throwable t = ExceptionUtils.unwrapInvocationTargetException(e);
                        ExceptionUtils.handleThrowable(t);
                        throw new JasperException(t);
                    }

                    servlet.init(config);

                    if (theServlet != null) {
                        ctxt.getRuntimeContext().incrementJspReloadCount();
                    }

                    theServlet = servlet;
                    reload = false;
                    // Volatile 'reload' forces in order write of 'theServlet' and new servlet object
                }
            }
        }
        return theServlet;
    }

    /**
     * Returns the servlet context.
     *
     * @return the servlet context
     */
    public ServletContext getServletContext() {
        return ctxt.getServletContext();
    }

    /**
     * Sets the compilation exception for this JspServletWrapper.
     *
     * @param je The compilation exception
     */
    public void setCompilationException(JasperException je) {
        this.compileException = je;
    }

    /**
     * Sets the last-modified time of the servlet class file associated with this JspServletWrapper.
     *
     * @param lastModified Last-modified time of servlet class
     */
    public void setServletClassLastModifiedTime(long lastModified) {
        // DCL requires servletClassLastModifiedTime be volatile
        // to force read and write barriers on access/set
        // (and to get atomic write of long)
        if (this.servletClassLastModifiedTime < lastModified) {
            synchronized (this) {
                if (this.servletClassLastModifiedTime < lastModified) {
                    this.servletClassLastModifiedTime = lastModified;
                    reload = true;
                    // Really need to unload the old class but can't do that. Do
                    // the next best thing which is throw away the JspLoader so
                    // a new loader will be created which will load the new
                    // class.
                    // TODO Are there inefficiencies between reload and the
                    // isOutDated() check?
                    ctxt.clearJspLoader();
                }
            }
        }
    }

    /**
     * Compile (if needed) and load a tag file.
     *
     * @return the loaded class
     *
     * @throws JasperException Error compiling or loading tag file
     */
    public Class<?> loadTagFile() throws JasperException {

        try {
            if (ctxt.isRemoved()) {
                throw new FileNotFoundException(jspUri);
            }
            if (options.getDevelopment() || mustCompile) {
                synchronized (this) {
                    if (options.getDevelopment() || mustCompile) {
                        ctxt.compile();
                        mustCompile = false;
                    }
                }
            } else {
                if (compileException != null) {
                    throw compileException;
                }
            }

            if (getReloadInternal() || tagHandlerClass == null) {
                synchronized (this) {
                    if (getReloadInternal() || tagHandlerClass == null) {
                        tagHandlerClass = ctxt.load();
                        // Volatile 'reload' forces in order write of 'tagHandlerClass'
                        reload = false;
                    }
                }
            }
        } catch (FileNotFoundException ex) {
            throw new JasperException(ex);
        }

        return tagHandlerClass;
    }

    /**
     * Compile and load a prototype for the Tag file. This is needed when compiling tag files with circular
     * dependencies. A prototype (skeleton) with no dependencies on other tag files is generated and compiled.
     *
     * @return the loaded class
     *
     * @throws JasperException Error compiling or loading tag file
     */
    public Class<?> loadTagFilePrototype() throws JasperException {

        ctxt.setPrototypeMode(true);
        try {
            return loadTagFile();
        } finally {
            ctxt.setPrototypeMode(false);
        }
    }

    /**
     * Get a list of files that the current page has source dependency on.
     *
     * @return the map of dependent resources
     */
    public Map<String,Long> getDependants() {
        try {
            Object target;
            if (isTagFile) {
                if (reload) {
                    synchronized (this) {
                        if (reload) {
                            tagHandlerClass = ctxt.load();
                            reload = false;
                        }
                    }
                }
                target = tagHandlerClass.getConstructor().newInstance();
            } else {
                target = getServlet();
            }
            if (target instanceof JspSourceDependent) {
                return ((JspSourceDependent) target).getDependants();
            }
        } catch (AbstractMethodError ame) {
            // Almost certainly a pre Tomcat 7.0.17 compiled JSP using the old
            // version of the interface. Force a re-compile.
            return ALWAYS_OUTDATED_DEPENDENCIES;
        } catch (Throwable ex) {
            ExceptionUtils.handleThrowable(ex);
        }
        return null;
    }

    /**
     * Returns whether this wrapper is for a tag file.
     *
     * @return {@code true} if this is a tag file
     */
    public boolean isTagFile() {
        return this.isTagFile;
    }

    /**
     * Increments and returns the trip count.
     *
     * @return the trip count before incrementing
     */
    public int incTripCount() {
        return tripCount++;
    }

    /**
     * Decrements and returns the trip count.
     *
     * @return the trip count after decrementing
     */
    public int decTripCount() {
        return tripCount--;
    }

    /**
     * Returns the JSP URI.
     *
     * @return the JSP URI
     */
    public String getJspUri() {
        return jspUri;
    }

    /**
     * Returns the unload handle for managing JSP unloading.
     *
     * @return the unload handle
     */
    public FastRemovalDequeue<JspServletWrapper>.Entry getUnloadHandle() {
        return unloadHandle;
    }

    /**
     * Services the request, compiling and loading the servlet if necessary.
     *
     * @param request The HTTP request
     * @param response The HTTP response
     * @param precompile Whether this is a precompile-only request
     * @throws ServletException if a servlet error occurs
     * @throws IOException if an I/O error occurs
     * @throws FileNotFoundException if the JSP file is not found
     */
    public void service(HttpServletRequest request, HttpServletResponse response, boolean precompile)
            throws ServletException, IOException, FileNotFoundException {

        Servlet servlet;

        try {

            if (ctxt.isRemoved()) {
                throw new FileNotFoundException(jspUri);
            }

            if ((available > 0L) && (available < Long.MAX_VALUE)) {
                if (available > System.currentTimeMillis()) {
                    response.setDateHeader("Retry-After", available);
                    response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                            Localizer.getMessage("jsp.error.unavailable"));
                    return;
                }

                // Wait period has expired. Reset.
                available = 0;
            }

            /*
             * (1) Compile
             */
            if (options.getDevelopment() || mustCompile) {
                synchronized (this) {
                    if (options.getDevelopment() || mustCompile) {
                        // The following sets reload to true, if necessary
                        ctxt.compile();
                        mustCompile = false;
                    }
                }
            } else {
                if (compileException != null) {
                    // Throw cached compilation exception
                    throw compileException;
                }
            }

            /*
             * (2) (Re)load servlet class file
             */
            servlet = getServlet();

            // If a page is to be precompiled only, return.
            if (precompile) {
                return;
            }

        } catch (FileNotFoundException fnfe) {
            // File has been removed. Let caller handle this.
            throw fnfe;
        } catch (ServletException | IOException | IllegalStateException ex) {
            if (options.getDevelopment()) {
                throw handleJspException(ex);
            }
            throw ex;
        } catch (Exception e) {
            if (options.getDevelopment()) {
                throw handleJspException(e);
            }
            throw new JasperException(e);
        }

        try {
            /*
             * (3) Handle limitation of number of loaded Jsps
             */
            if (unloadAllowed) {
                synchronized (this) {
                    if (unloadByCount) {
                        long jspQueueUpdate = ctxt.getRuntimeContext().getLastJspQueueUpdateNanos();
                        if (unloadHandle == null) {
                            unloadHandle = ctxt.getRuntimeContext().push(this);
                        } else if (lastJspQueueUpdate != jspQueueUpdate) {
                            // Limit queue re-ordering to a single move per
                            // background checkUnload() cycle.
                            ctxt.getRuntimeContext().makeYoungest(unloadHandle);
                        }
                        lastJspQueueUpdate = jspQueueUpdate;
                    }
                    // Always record the usage time, so an actively used JSP is
                    // never seen as idle by checkUnload(), independent of how
                    // often the queue order above was updated.
                    lastUsageTimeNanos = System.nanoTime();
                }
            }

            /*
             * (4) Service request
             */
            if (servlet instanceof SingleThreadModel) {
                // sync on the wrapper so that the freshness
                // of the page is determined right before servicing
                synchronized (this) {
                    servlet.service(request, response);
                }
            } else {
                servlet.service(request, response);
            }
        } catch (UnavailableException ex) {
            String includeRequestUri = (String) request.getAttribute(RequestDispatcher.INCLUDE_REQUEST_URI);
            if (includeRequestUri != null) {
                // This file was included. Throw an exception as
                // a response.sendError() will be ignored by the
                // servlet engine.
                throw ex;
            }

            int unavailableSeconds = ex.getUnavailableSeconds();
            if (unavailableSeconds <= 0) {
                unavailableSeconds = 60; // Arbitrary default
            }
            available = System.currentTimeMillis() + (unavailableSeconds * 1000L);
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, ex.getMessage());
        } catch (ServletException | IllegalStateException ex) {
            if (options.getDevelopment()) {
                throw handleJspException(ex);
            }
            throw ex;
        } catch (IOException ioe) {
            if (options.getDevelopment()) {
                throw new IOException(handleJspException(ioe).getMessage(), ioe);
            }
            throw ioe;
        } catch (Exception e) {
            if (options.getDevelopment()) {
                throw handleJspException(e);
            }
            throw new JasperException(e);
        }
    }

    /**
     * Destroys the wrapped servlet, if any.
     */
    public void destroy() {
        if (theServlet != null) {
            try {
                theServlet.destroy();
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                log.error(Localizer.getMessage("jsp.error.servlet.destroy.failed"), t);
            }
            InstanceManager instanceManager = InstanceManagerFactory.getInstanceManager(config);
            try {
                instanceManager.destroyInstance(theServlet);
            } catch (Exception e) {
                Throwable t = ExceptionUtils.unwrapInvocationTargetException(e);
                ExceptionUtils.handleThrowable(t);
                // Log any exception, since it can't be passed along
                log.error(Localizer.getMessage("jsp.error.servlet.destroy.failed"), t);
            }
        }
    }

    /**
     * Returns the time of the last modification test.
     *
     * @return the time of the last modification test in milliseconds since the epoch, derived from the current value
     *             of {@link System#currentTimeMillis()} and the time elapsed since the test, or zero if no
     *             modification test has been performed or the next test has been forced
     */
    public long getLastModificationTest() {
        return toEpochMillis(lastModificationTestNanos);
    }

    /**
     * Sets the time of the last modification test.
     *
     * @param lastModificationTest The time to set in milliseconds since the epoch. A value of zero or less makes the
     *                                 next modification test run whatever the modification test interval.
     */
    public void setLastModificationTest(long lastModificationTest) {
        if (lastModificationTest <= 0) {
            lastModificationTestNanos = null;
        } else {
            lastModificationTestNanos = Long.valueOf(System.nanoTime() -
                    TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis() - lastModificationTest));
        }
    }

    /**
     * Returns the time of the last modification test for use in calculating elapsed time.
     *
     * @return the time of the last modification test, measured with {@link System#nanoTime()}, or {@code null} if no
     *             modification test has been performed or the next test has been forced
     */
    public Long getLastModificationTestNanos() {
        return lastModificationTestNanos;
    }

    /**
     * Sets the time of the last modification test.
     *
     * @param lastModificationTestNanos The time to set, measured with {@link System#nanoTime()}, or {@code null} to
     *                                      make the next modification test run whatever the modification test
     *                                      interval
     */
    public void setLastModificationTestNanos(Long lastModificationTestNanos) {
        this.lastModificationTestNanos = lastModificationTestNanos;
    }

    /**
     * Returns the time of the last usage.
     *
     * @return the time of the last usage in milliseconds since the epoch, derived from the current value of
     *             {@link System#currentTimeMillis()} and the time elapsed since the last usage
     */
    public long getLastUsageTime() {
        return toEpochMillis(Long.valueOf(lastUsageTimeNanos));
    }

    /**
     * Returns the time of the last usage for use in calculating elapsed time.
     *
     * @return the time of the last usage, measured with {@link System#nanoTime()}
     */
    public long getLastUsageTimeNanos() {
        return lastUsageTimeNanos;
    }

    private static long toEpochMillis(Long nanoTime) {
        if (nanoTime == null) {
            return 0;
        }
        return System.currentTimeMillis() - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanoTime.longValue());
    }

    /**
     * <p>
     * Attempts to construct a JasperException that contains helpful information about what went wrong. Uses the JSP
     * compiler system to translate the line number in the generated servlet that originated the exception to a line
     * number in the JSP. Then constructs an exception containing that information, and a snippet of the JSP to help
     * debugging. Please see <a href="https://bz.apache.org/bugzilla/show_bug.cgi?id=37062">BZ 37062</a> for more
     * details.
     * </p>
     *
     * @param ex the exception that was the cause of the problem.
     *
     * @return a JasperException with more detailed information
     */
    protected JasperException handleJspException(Exception ex) {
        try {
            Throwable realException = ex;
            // Unwrap Servlet exception once
            if (ex instanceof ServletException) {
                Throwable rootCause = ((ServletException) ex).getRootCause();
                if (rootCause != null) {
                    realException = rootCause;
                }
            }

            // Find the first stack frame that represents code generated by
            // Jasper
            StackTraceElement[] frames = realException.getStackTrace();
            StackTraceElement jspFrame = null;

            String servletPackageName = ctxt.getBasePackageName();
            for (StackTraceElement frame : frames) {
                if (frame.getClassName().startsWith(servletPackageName)) {
                    jspFrame = frame;
                    break;
                }
            }

            SmapStratum smap = null;

            if (jspFrame != null) {
                smap = ctxt.getCompiler().getSmap(jspFrame.getClassName());
            }

            if (smap == null) {
                // If we couldn't find a frame in the stack trace corresponding
                // to the generated servlet class, or we don't have a copy of the
                // smap to hand, we can't really add anything
                return new JasperException(ex);
            }

            @SuppressWarnings("null")
            int javaLineNumber = jspFrame.getLineNumber();
            SmapInput source = smap.getInputLineNumber(javaLineNumber);

            // If the line number is less than one we couldn't find out
            // where in the JSP things went wrong
            if (source.getLineNumber() < 1) {
                throw new JasperException(ex);
            }

            JavacErrorDetail detail = new JavacErrorDetail(jspFrame.getMethodName(), javaLineNumber,
                    source.getFileName(), source.getLineNumber(), null, ctxt);

            if (options.getDisplaySourceFragment()) {
                return new JasperException(
                        Localizer.getMessage("jsp.exception", detail.getJspFileName(), "" + source.getLineNumber()) +
                                System.lineSeparator() + System.lineSeparator() + detail.getJspExtract() +
                                System.lineSeparator() + System.lineSeparator() + "Stacktrace:",
                        ex);

            }

            return new JasperException(
                    Localizer.getMessage("jsp.exception", detail.getJspFileName(), "" + source.getLineNumber()), ex);
        } catch (Exception e) {
            // If anything goes wrong, just revert to the original behaviour
            if (ex instanceof JasperException) {
                return (JasperException) ex;
            }
            return new JasperException(ex);
        }
    }
}
