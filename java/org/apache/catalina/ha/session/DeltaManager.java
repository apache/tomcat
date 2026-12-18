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
package org.apache.catalina.ha.session;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Session;
import org.apache.catalina.ha.ClusterManager;
import org.apache.catalina.ha.ClusterMessage;
import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.io.ReplicationStream;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;

/**
 * The DeltaManager manages replicated sessions by only replicating the deltas in data. For applications written to
 * handle this, the DeltaManager is the optimal way of replicating data.
 * <p>
 * This manager extends {@link ClusterManagerBase} and does not persist sessions.
 * <p>
 * <b>IMPLEMENTATION NOTE </b>: Correct behavior of session storing and reloading depends upon external calls to the
 * <code>start()</code> and <code>stop()</code> methods of this class at the correct times.
 */
public class DeltaManager extends ClusterManagerBase {

    // ---------------------------------------------------- Security Classes
    /**
     * The log instance for this class.
     */
    public final Log log = LogFactory.getLog(DeltaManager.class);

    /**
     * The string manager for this package.
     */
    protected static final StringManager sm = StringManager.getManager(DeltaManager.class);

    private static final String[] EMPTY_STRING_ARRAY = new String[0];

    // ----------------------------------------------------- Instance Variables

    /**
     * The name of this manager.
     */
    protected String name = null;

    private boolean expireSessionsOnShutdown = false;
    private boolean notifySessionListenersOnReplication = true;
    private boolean notifyContainerListenersOnReplication = true;
    private volatile boolean stateTransferred = false;
    private volatile boolean noContextManagerReceived = false;
    private int stateTransferTimeout = 60;
    private boolean sendAllSessions = true;
    private int sendAllSessionsSize = 1000;
    private boolean enableStatistics = true;

    /**
     * wait time between send session block (default 2 sec)
     */
    private int sendAllSessionsWaitTime = 2 * 1000;
    private final ArrayList<SessionMessage> receivedMessageQueue = new ArrayList<>();
    private boolean receiverQueue = false;
    private boolean stateTimestampDrop = true;
    private volatile long stateTransferCreateSendTime;
    /**
     * The wall clock time at which the current request for all sessions was created. Used for log messages only.
     */
    private volatile long stateTransferRequestTime;

    /**
     * The member the current request for all sessions was sent to.
     */
    private volatile Member stateTransferMember;

    // -------------------------------------------------------- stats attributes

    private final AtomicLong sessionReplaceCounter = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_GET_ALL_SESSIONS = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_ALL_SESSION_DATA = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_SESSION_CREATED = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_SESSION_EXPIRED = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_SESSION_ACCESSED = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_SESSION_DELTA = new AtomicLong(0);
    private final AtomicInteger counterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE = new AtomicInteger(0);
    private final AtomicLong counterReceive_EVT_CHANGE_SESSION_ID = new AtomicLong(0);
    private final AtomicLong counterReceive_EVT_ALL_SESSION_NOCONTEXTMANAGER = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_GET_ALL_SESSIONS = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_ALL_SESSION_DATA = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_SESSION_CREATED = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_SESSION_DELTA = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_SESSION_ACCESSED = new AtomicLong(0);
    private final AtomicLong counterSend_EVT_SESSION_EXPIRED = new AtomicLong(0);
    private final AtomicInteger counterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE = new AtomicInteger(0);
    private final AtomicLong counterSend_EVT_CHANGE_SESSION_ID = new AtomicLong(0);
    private final AtomicInteger counterNoStateTransferred = new AtomicInteger(0);


    // ------------------------------------------------------------- Constructor
    /**
     * Default constructor.
     */
    public DeltaManager() {
        super();
    }

    // ------------------------------------------------------------- Properties

    @Override
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public String getName() {
        return name;
    }

    /**
     * Get the send counter for EVT_GET_ALL_SESSIONS events.
     *
     * @return the counterSend_EVT_GET_ALL_SESSIONS value.
     */
    public long getCounterSend_EVT_GET_ALL_SESSIONS() {
        return counterSend_EVT_GET_ALL_SESSIONS.get();
    }

    /**
     * Get the send counter for EVT_SESSION_ACCESSED events.
     *
     * @return the counterSend_EVT_SESSION_ACCESSED value.
     */
    public long getCounterSend_EVT_SESSION_ACCESSED() {
        return counterSend_EVT_SESSION_ACCESSED.get();
    }

    /**
     * Get the send counter for EVT_SESSION_CREATED events.
     *
     * @return the counterSend_EVT_SESSION_CREATED value.
     */
    public long getCounterSend_EVT_SESSION_CREATED() {
        return counterSend_EVT_SESSION_CREATED.get();
    }

    /**
     * Get the send counter for EVT_SESSION_DELTA events.
     *
     * @return the counterSend_EVT_SESSION_DELTA value.
     */
    public long getCounterSend_EVT_SESSION_DELTA() {
        return counterSend_EVT_SESSION_DELTA.get();
    }

    /**
     * Get the send counter for EVT_SESSION_EXPIRED events.
     *
     * @return the counterSend_EVT_SESSION_EXPIRED value.
     */
    public long getCounterSend_EVT_SESSION_EXPIRED() {
        return counterSend_EVT_SESSION_EXPIRED.get();
    }

    /**
     * Get the send counter for EVT_ALL_SESSION_DATA events.
     *
     * @return the counterSend_EVT_ALL_SESSION_DATA value.
     */
    public long getCounterSend_EVT_ALL_SESSION_DATA() {
        return counterSend_EVT_ALL_SESSION_DATA.get();
    }

    /**
     * Get the send counter for EVT_ALL_SESSION_TRANSFERCOMPLETE events.
     *
     * @return the counterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE value.
     */
    public int getCounterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE() {
        return counterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE.get();
    }

    /**
     * Get the send counter for EVT_CHANGE_SESSION_ID events.
     *
     * @return the counterSend_EVT_CHANGE_SESSION_ID value.
     */
    public long getCounterSend_EVT_CHANGE_SESSION_ID() {
        return counterSend_EVT_CHANGE_SESSION_ID.get();
    }

    /**
     * Get the receive counter for EVT_ALL_SESSION_DATA events.
     *
     * @return the counterReceive_EVT_ALL_SESSION_DATA value.
     */
    public long getCounterReceive_EVT_ALL_SESSION_DATA() {
        return counterReceive_EVT_ALL_SESSION_DATA.get();
    }

    /**
     * Get the receive counter for EVT_GET_ALL_SESSIONS events.
     *
     * @return the counterReceive_EVT_GET_ALL_SESSIONS value.
     */
    public long getCounterReceive_EVT_GET_ALL_SESSIONS() {
        return counterReceive_EVT_GET_ALL_SESSIONS.get();
    }

    /**
     * Get the receive counter for EVT_SESSION_ACCESSED events.
     *
     * @return the counterReceive_EVT_SESSION_ACCESSED value.
     */
    public long getCounterReceive_EVT_SESSION_ACCESSED() {
        return counterReceive_EVT_SESSION_ACCESSED.get();
    }

    /**
     * Get the receive counter for EVT_SESSION_CREATED events.
     *
     * @return the counterReceive_EVT_SESSION_CREATED value.
     */
    public long getCounterReceive_EVT_SESSION_CREATED() {
        return counterReceive_EVT_SESSION_CREATED.get();
    }

    /**
     * Get the receive counter for EVT_SESSION_DELTA events.
     *
     * @return the counterReceive_EVT_SESSION_DELTA value.
     */
    public long getCounterReceive_EVT_SESSION_DELTA() {
        return counterReceive_EVT_SESSION_DELTA.get();
    }

    /**
     * Get the receive counter for EVT_SESSION_EXPIRED events.
     *
     * @return the counterReceive_EVT_SESSION_EXPIRED value.
     */
    public long getCounterReceive_EVT_SESSION_EXPIRED() {
        return counterReceive_EVT_SESSION_EXPIRED.get();
    }


    /**
     * Get the receive counter for EVT_ALL_SESSION_TRANSFERCOMPLETE events.
     *
     * @return the counterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE value.
     */
    public int getCounterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE() {
        return counterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE.get();
    }

    /**
     * Get the receive counter for EVT_CHANGE_SESSION_ID events.
     *
     * @return the counterReceive_EVT_CHANGE_SESSION_ID value.
     */
    public long getCounterReceive_EVT_CHANGE_SESSION_ID() {
        return counterReceive_EVT_CHANGE_SESSION_ID.get();
    }

    /**
     * Get the receive counter for EVT_ALL_SESSION_NOCONTEXTMANAGER events.
     *
     * @return the counterReceive_EVT_ALL_SESSION_NOCONTEXTMANAGER value.
     */
    public long getCounterReceive_EVT_ALL_SESSION_NOCONTEXTMANAGER() {
        return counterReceive_EVT_ALL_SESSION_NOCONTEXTMANAGER.get();
    }

    /**
     * Get the session replace counter.
     *
     * @return the sessionReplaceCounter value.
     */
    public long getSessionReplaceCounter() {
        return sessionReplaceCounter.get();
    }

    /**
     * @return Returns the counterNoStateTransferred.
     *
     * @deprecated Use {@link #getCounterNoStateTransferred()}. Will be removed in Tomcat 10 onwards.
     */
    @Deprecated
    public int getCounterNoStateTransfered() {
        return getCounterNoStateTransferred();
    }

    /**
     * @return Returns the counterNoStateTransferred.
     */
    public int getCounterNoStateTransferred() {
        return counterNoStateTransferred.get();
    }

    /**
     * Get the current size of the received message queue.
     *
     * @return the queue size
     */
    public int getReceivedQueueSize() {
        synchronized (receivedMessageQueue) {
            return receivedMessageQueue.size();
        }
    }

    /**
     * Get the state transfer timeout value.
     *
     * @return the stateTransferTimeout value.
     */
    public int getStateTransferTimeout() {
        return stateTransferTimeout;
    }

    /**
     * Set the state transfer timeout.
     *
     * @param timeoutAllSession The timeout value
     */
    public void setStateTransferTimeout(int timeoutAllSession) {
        this.stateTransferTimeout = timeoutAllSession;
    }

    /**
     * Check if the state transfer is complete.
     *
     * @return <code>true</code> if the state transfer is complete.
     *
     * @deprecated Use {@link #getStateTransferred()}. Will be removed in Tomcat 10 onwards.
     */
    @Deprecated
    public boolean getStateTransfered() {
        return getStateTransferred();
    }

    /**
     * Set that state transferred is complete
     *
     * @param stateTransferred Flag value
     *
     * @deprecated Use {@link #setStateTransferred(boolean)}. Will be removed in Tomcat 10 onwards.
     */
    @Deprecated
    public void setStateTransfered(boolean stateTransferred) {
        setStateTransferred(stateTransferred);
    }

    /**
     * @return <code>true</code> if the state transfer is complete.
     */
    public boolean getStateTransferred() {
        return stateTransferred;
    }

    /**
     * Set that state transferred is complete
     *
     * @param stateTransferred Flag value
     */
    public void setStateTransferred(boolean stateTransferred) {
        this.stateTransferred = stateTransferred;
    }

    /**
     * Check if a no-context-manager signal has been received.
     *
     * @return true if no context manager received
     */
    public boolean isNoContextManagerReceived() {
        return noContextManagerReceived;
    }

    /**
     * Set whether a no-context-manager signal has been received.
     *
     * @param noContextManagerReceived The flag value
     */
    public void setNoContextManagerReceived(boolean noContextManagerReceived) {
        this.noContextManagerReceived = noContextManagerReceived;
    }

    /**
     * Get the wait time for sending all sessions.
     *
     * @return the sendAllSessionsWaitTime in milliseconds
     */
    public int getSendAllSessionsWaitTime() {
        return sendAllSessionsWaitTime;
    }

    /**
     * Set the wait time for sending all sessions.
     *
     * @param sendAllSessionsWaitTime The wait time in milliseconds
     */
    public void setSendAllSessionsWaitTime(int sendAllSessionsWaitTime) {
        this.sendAllSessionsWaitTime = sendAllSessionsWaitTime;
    }

    /**
     * Check if state timestamp drop is enabled.
     *
     * @return the stateTimestampDrop flag
     */
    public boolean isStateTimestampDrop() {
        return stateTimestampDrop;
    }

    /**
     * Set the state timestamp drop flag.
     *
     * @param isTimestampDrop The new flag value
     */
    public void setStateTimestampDrop(boolean isTimestampDrop) {
        this.stateTimestampDrop = isTimestampDrop;
    }

    /**
     * Check if sending all sessions is enabled.
     *
     * @return the sendAllSessions flag
     */
    public boolean isSendAllSessions() {
        return sendAllSessions;
    }

    /**
     * Set whether to send all sessions during replication.
     *
     * @param sendAllSessions The flag value
     */
    public void setSendAllSessions(boolean sendAllSessions) {
        this.sendAllSessions = sendAllSessions;
    }

    /**
     * Get the batch size for sending all sessions.
     *
     * @return the sendAllSessionsSize value
     */
    public int getSendAllSessionsSize() {
        return sendAllSessionsSize;
    }

    /**
     * Set the batch size for sending all sessions.
     *
     * @param sendAllSessionsSize The batch size value. Must be a positive integer.
     *
     * @throws IllegalArgumentException if the batch size is not a positive integer
     */
    public void setSendAllSessionsSize(int sendAllSessionsSize) {
        if (sendAllSessionsSize <= 0) {
            throw new IllegalArgumentException(
                    sm.getString("deltaManager.sendAllSessionsSize.invalid", Integer.valueOf(sendAllSessionsSize)));
        }
        this.sendAllSessionsSize = sendAllSessionsSize;
    }

    /**
     * Check if session listeners are notified on replication.
     *
     * @return the notifySessionListenersOnReplication flag
     */
    public boolean isNotifySessionListenersOnReplication() {
        return notifySessionListenersOnReplication;
    }

    /**
     * Set whether to notify session listeners on replication.
     *
     * @param notifySessionListenersOnReplication The flag value
     */
    public void setNotifySessionListenersOnReplication(boolean notifySessionListenersOnReplication) {
        this.notifySessionListenersOnReplication = notifySessionListenersOnReplication;
    }


    /**
     * Check if sessions should be expired on shutdown.
     *
     * @return true if sessions are expired on shutdown
     */
    public boolean isExpireSessionsOnShutdown() {
        return expireSessionsOnShutdown;
    }

    /**
     * Set whether to expire sessions on shutdown.
     *
     * @param expireSessionsOnShutdown The flag value
     */
    public void setExpireSessionsOnShutdown(boolean expireSessionsOnShutdown) {
        this.expireSessionsOnShutdown = expireSessionsOnShutdown;
    }

    /**
     * Check if container listeners are notified on replication.
     *
     * @return true if container listeners are notified on replication
     */
    public boolean isNotifyContainerListenersOnReplication() {
        return notifyContainerListenersOnReplication;
    }

    /**
     * Set whether to notify container listeners on replication.
     *
     * @param notifyContainerListenersOnReplication The flag value
     */
    public void setNotifyContainerListenersOnReplication(boolean notifyContainerListenersOnReplication) {
        this.notifyContainerListenersOnReplication = notifyContainerListenersOnReplication;
    }

    /**
     * Check if statistics collection is enabled.
     *
     * @return the enableStatistics flag
     */
    public boolean getEnableStatistics() {
        return this.enableStatistics;
    }

    /**
     * Set whether statistics collection is enabled.
     *
     * @param enableStatistics The flag value
     */
    public void setEnableStatistics(boolean enableStatistics) {
        this.enableStatistics = enableStatistics;
    }

    // --------------------------------------------------------- Public Methods

    @Override
    public Session createSession(String sessionId) {
        return createSession(sessionId, true);
    }

    /**
     * Create new session with check maxActiveSessions and send session creation to other cluster nodes.
     *
     * @param sessionId  The session id that should be used for the session
     * @param distribute <code>true</code> to replicate the new session
     *
     * @return The session
     */
    public Session createSession(String sessionId, boolean distribute) {
        DeltaSession session = (DeltaSession) super.createSession(sessionId);
        if (distribute) {
            sendCreateSession(session.getId(), session);
        }
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.createSession.newSession", session.getId(),
                    Integer.valueOf(sessions.size())));
        }
        return session;
    }

    /**
     * Send create session event to all backup node
     *
     * @param sessionId The session id of the session
     * @param session   The session object
     */
    protected void sendCreateSession(String sessionId, DeltaSession session) {
        if (cluster.getMembers().length > 0) {
            SessionMessage msg = new SessionMessageImpl(getName(), SessionMessage.EVT_SESSION_CREATED, null, sessionId,
                    sessionId + "-" + System.currentTimeMillis());
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("deltaManager.sendMessage.newSession", name, sessionId));
            }
            msg.setTimestamp(session.getCreationTime());
            if (enableStatistics) {
                counterSend_EVT_SESSION_CREATED.incrementAndGet();
            }
            send(msg);
        }
    }

    /**
     * Send messages to other backup member (domain or all)
     *
     * @param msg Session message
     */
    protected void send(SessionMessage msg) {
        if (cluster != null) {
            cluster.send(msg);
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * Creates new DeltaSession instance.
     */
    @Override
    public Session createEmptySession() {
        return new DeltaSession(this);
    }

    /**
     * Get new session class to be used in the doLoad() method.
     *
     * @return a new session
     *
     * @deprecated Unused. This will be removed in Tomcat 10.
     */
    @Deprecated
    protected DeltaSession getNewDeltaSession() {
        return new DeltaSession(this);
    }

    @Override
    public void changeSessionId(Session session) {
        rotateSessionId(session);
    }

    @Override
    public String rotateSessionId(Session session) {
        return rotateSessionId(session, true);
    }

    @Override
    public void changeSessionId(Session session, String newId) {
        changeSessionId(session, newId, true);
    }

    /**
     * @param session The session
     * @param notify  Notify change
     *
     * @deprecated Will be removed in Tomcat 10
     */
    @Deprecated
    protected void changeSessionId(Session session, boolean notify) {
        String orgSessionID = session.getId();
        super.changeSessionId(session);
        if (notify) {
            sendChangeSessionId(session.getId(), orgSessionID);
        }
    }

    protected String rotateSessionId(Session session, boolean notify) {
        String orgSessionID = session.getId();
        String newId = super.rotateSessionId(session);
        if (notify) {
            sendChangeSessionId(session.getId(), orgSessionID);
        }
        return newId;
    }

    /**
     * Change the session ID and optionally notify cluster members.
     *
     * @param session The session whose ID should be changed
     * @param newId The new session ID
     * @param notify Whether to notify cluster members of the change
     */
    protected void changeSessionId(Session session, String newId, boolean notify) {
        String orgSessionID = session.getId();
        super.changeSessionId(session, newId);
        if (notify) {
            sendChangeSessionId(session.getId(), orgSessionID);
        }
    }

    /**
     * Send a session ID change notification to cluster members.
     *
     * @param newSessionID The new session ID
     * @param orgSessionID The original session ID
     */
    protected void sendChangeSessionId(String newSessionID, String orgSessionID) {
        if (cluster.getMembers().length > 0) {
            try {
                // serialize sessionID
                byte[] data = serializeSessionId(newSessionID);
                // notify change sessionID
                SessionMessage msg = new SessionMessageImpl(getName(), SessionMessage.EVT_CHANGE_SESSION_ID, data,
                        orgSessionID, orgSessionID + "-" + System.currentTimeMillis());
                msg.setTimestamp(System.currentTimeMillis());
                if (enableStatistics) {
                    counterSend_EVT_CHANGE_SESSION_ID.incrementAndGet();
                }
                send(msg);
            } catch (IOException ioe) {
                log.error(sm.getString("deltaManager.unableSerializeSessionID", newSessionID), ioe);
            }
        }
    }

    /**
     * serialize sessionID
     *
     * @param sessionId Session id to serialize
     *
     * @return byte array with serialized session id
     *
     * @throws IOException if an input/output error occurs
     */
    protected byte[] serializeSessionId(String sessionId) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(bos);
        oos.writeUTF(sessionId);
        oos.flush();
        oos.close();
        return bos.toByteArray();
    }

    /**
     * Load sessionID
     *
     * @param data serialized session id
     *
     * @return session id
     *
     * @throws IOException if an input/output error occurs
     */
    protected String deserializeSessionId(byte[] data) throws IOException {
        ReplicationStream ois = getReplicationStream(data);
        String sessionId = ois.readUTF();
        ois.close();
        return sessionId;
    }

    /**
     * Load Deltarequest from external node Load the Class at container classloader
     *
     * @see DeltaRequest#readExternal(java.io.ObjectInput)
     *
     * @param session Corresponding session
     * @param data    message data
     *
     * @return The request
     *
     * @throws ClassNotFoundException Serialization error
     * @throws IOException            IO error with serialization
     *
     * @deprecated Unused. This will be removed in Tomcat 10. Calling this method may result in a deadlock. See:
     *                 https://bz.apache.org/bugzilla/show_bug.cgi?id=62841
     */
    @Deprecated
    protected DeltaRequest deserializeDeltaRequest(DeltaSession session, byte[] data)
            throws ClassNotFoundException, IOException {
        session.lock();
        try {
            ReplicationStream ois = getReplicationStream(data);
            session.getDeltaRequest().readExternal(ois);
            ois.close();
            return session.getDeltaRequest();
        } finally {
            session.unlock();
        }
    }

    /**
     * serialize DeltaRequest
     *
     * @see DeltaRequest#writeExternal(java.io.ObjectOutput)
     *
     * @param session      Associated session
     * @param deltaRequest The request to serialize
     *
     * @return serialized delta request
     *
     * @throws IOException IO error with serialization
     *
     * @deprecated Unused. This will be removed in Tomcat 10. Calling this method may result in a deadlock. See:
     *                 https://bz.apache.org/bugzilla/show_bug.cgi?id=62841
     */
    @Deprecated
    protected byte[] serializeDeltaRequest(DeltaSession session, DeltaRequest deltaRequest) throws IOException {
        session.lock();
        try {
            return deltaRequest.serialize();
        } finally {
            session.unlock();
        }
    }

    /**
     * Load sessions from other cluster node.
     * <p>
     * FIXME replace currently sessions with same id without notification.
     * <p>
     * FIXME SSO handling is not really correct with the session replacement!
     *
     * @param data Serialized data
     *
     * @exception ClassNotFoundException if a serialized class cannot be found during the reload
     * @exception IOException            if an input/output error occurs
     */
    protected void deserializeSessions(byte[] data) throws ClassNotFoundException, IOException {

        // Open an input stream to the specified pathname, if any
        // Load the previously unloaded active sessions
        try (ObjectInputStream ois = getReplicationStream(data)) {
            Integer count = (Integer) ois.readObject();
            int n = count.intValue();
            for (int i = 0; i < n; i++) {
                DeltaSession session = (DeltaSession) createEmptySession();
                session.readObjectData(ois);
                session.setManager(this);
                session.setValid(true);
                session.setPrimarySession(false);
                // in case the nodes in the cluster are out of
                // time synch, this will make sure that we have the
                // correct timestamp, isValid returns true, cause
                // accessCount=1
                session.access();
                // make sure that the session gets ready to expire if
                // needed
                session.setAccessCount(0);
                session.resetDeltaRequest();
                // FIXME How inform other session id cache like SingleSignOn
                if (findSession(session.getIdInternal()) != null) {
                    if (enableStatistics) {
                        sessionReplaceCounter.incrementAndGet();
                    }
                    // FIXME better is to grap this sessions again !
                    if (log.isWarnEnabled()) {
                        log.warn(sm.getString("deltaManager.loading.existing.session", session.getIdInternal()));
                    }
                }
                add(session);
                if (notifySessionListenersOnReplication) {
                    session.tellNew();
                }
            }
        } catch (ClassNotFoundException e) {
            log.error(sm.getString("deltaManager.loading.cnfe", e), e);
            throw e;
        } catch (IOException ioe) {
            log.error(sm.getString("deltaManager.loading.ioe", ioe), ioe);
            throw ioe;
        }
    }


    /**
     * Save any currently active sessions in the appropriate persistence mechanism, if any. If persistence is not
     * supported, this method returns without doing anything.
     *
     * @param currentSessions Sessions to serialize
     *
     * @return serialized data
     *
     * @exception IOException if an input/output error occurs
     */
    protected byte[] serializeSessions(Session[] currentSessions) throws IOException {

        // Open an output stream to the specified pathname, if any
        ByteArrayOutputStream fos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(new BufferedOutputStream(fos))) {
            oos.writeObject(Integer.valueOf(currentSessions.length));
            for (Session currentSession : currentSessions) {
                ((DeltaSession) currentSession).writeObjectData(oos);
            }
            // Flush and close the output stream
            oos.flush();
        } catch (IOException ioe) {
            log.error(sm.getString("deltaManager.unloading.ioe", ioe), ioe);
            throw ioe;
        }

        // send object data as byte[]
        return fos.toByteArray();
    }

    /**
     * Start this component and implement the requirements of
     * {@link org.apache.catalina.util.LifecycleBase#startInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void startInternal() throws LifecycleException {

        super.startInternal();

        if (cluster == null) {
            throw new LifecycleException(sm.getString("deltaManager.noCluster", getName()));
        }

        // Load unloaded sessions, if any
        try {
            if (log.isInfoEnabled()) {
                String type = "unknown";
                if (cluster.getContainer() instanceof Host) {
                    type = "Host";
                } else if (cluster.getContainer() instanceof Engine) {
                    type = "Engine";
                }
                log.info(sm.getString("deltaManager.registerCluster", getName(), type, cluster.getClusterName()));
            }

            getAllClusterSessions();

        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            throw new LifecycleException(sm.getString("deltaManager.managerLoad"), t);
        }

        setState(LifecycleState.STARTING);
    }

    /**
     * get from first session master the backup from all clustered sessions
     *
     * @see #findSessionMasterMember()
     */
    public synchronized void getAllClusterSessions() {
        if (cluster != null && cluster.getMembers().length > 0) {
            long beforeSendTime = System.currentTimeMillis();
            // The start of the operation on the monotonic clock, from which waitForSendAllSessions() measures the
            // durations it reports, so that they include the time taken to send the request
            long beforeSendTimeNanos = System.nanoTime();
            Member mbr = findSessionMasterMember();
            if (mbr == null) { // No domain member found
                return;
            }
            SessionMessage msg = new SessionMessageImpl(this.getName(), SessionMessage.EVT_GET_ALL_SESSIONS, null,
                    "GET-ALL", "GET-ALL-" + getName());
            msg.setTimestamp(beforeSendTime);
            // set reference time
            stateTransferCreateSendTime = beforeSendTime;
            stateTransferRequestTime = beforeSendTime;
            // request session state
            if (enableStatistics) {
                counterSend_EVT_GET_ALL_SESSIONS.incrementAndGet();
            }
            // Reset both flags that terminate the wait for the state transfer,
            // so that a repeated transfer (context restart or JMX resync) does
            // not exit immediately on a response from a previous transfer
            stateTransferred = false;
            noContextManagerReceived = false;
            // FIXME This send call block the deploy thread, when sender waitForAck is enabled
            try {
                synchronized (receivedMessageQueue) {
                    receiverQueue = true;
                }
                cluster.send(msg, mbr, Channel.SEND_OPTIONS_ASYNCHRONOUS);
                if (log.isInfoEnabled()) {
                    log.info(sm.getString("deltaManager.waitForSessionState", getName(), mbr,
                            Integer.valueOf(getStateTransferTimeout())));
                }
                // FIXME At sender ack mode this method check only the state
                // transfer and resend is a problem!
                stateTransferMember = mbr;
                waitForSendAllSessions(beforeSendTimeNanos);
            } finally {
                synchronized (receivedMessageQueue) {
                    for (SessionMessage smsg : receivedMessageQueue) {
                        if (!stateTimestampDrop) {
                            messageReceived(smsg, smsg.getAddress());
                        } else {
                            if (smsg.getEventType() != SessionMessage.EVT_GET_ALL_SESSIONS &&
                                    smsg.getTimestamp() >= stateTransferCreateSendTime) {
                                // FIXME handle EVT_GET_ALL_SESSIONS later
                                messageReceived(smsg, smsg.getAddress());
                            } else {
                                if (log.isWarnEnabled()) {
                                    log.warn(sm.getString("deltaManager.dropMessage", getName(),
                                            smsg.getEventTypeString(), new Date(stateTransferCreateSendTime),
                                            new Date(smsg.getTimestamp())));
                                }
                            }
                        }
                    }
                    receivedMessageQueue.clear();
                    receiverQueue = false;
                }
            }
        } else {
            if (log.isInfoEnabled()) {
                log.info(sm.getString("deltaManager.noMembers", getName()));
            }
        }
    }

    /*
     * Whether the given member is currently a member of the cluster. A null member is treated as a member, so that the
     * wait for the session state does not check the membership.
     */
    private boolean isClusterMember(Member member) {
        if (member == null) {
            return true;
        }
        for (Member current : cluster.getMembers()) {
            if (member.equals(current)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Find the master of the session state
     *
     * @return master member of sessions
     */
    protected Member findSessionMasterMember() {
        Member mbr = null;
        Member[] mbrs = cluster.getMembers();
        if (mbrs.length != 0) {
            mbr = mbrs[0];
        }
        if (mbr == null && log.isWarnEnabled()) {
            log.warn(sm.getString("deltaManager.noMasterMember", getName(), ""));
        }
        if (mbr != null && log.isTraceEnabled()) {
            log.trace(sm.getString("deltaManager.foundMasterMember", getName(), mbr));
        }
        return mbr;
    }

    /**
     * Wait that cluster session state is transferred or timeout after 60 Sec With stateTransferTimeout == -1 wait that
     * backup is transferred (forever mode)
     *
     * @param beforeSendTime Start instant of the operation, measured with {@link System#nanoTime()}
     *
     * @deprecated Use {@link #waitForSendAllSessions(long, Member)}. This method will be removed in Tomcat 12.
     */
    @Deprecated
    protected void waitForSendAllSessions(long beforeSendTime) {
        waitForSendAllSessions(beforeSendTime, stateTransferMember);
    }

    /**
     * Wait that cluster session state is transferred or timeout after 60 Sec With stateTransferTimeout == -1 wait that
     * backup is transferred (forever mode). The wait also ends when the member the session state was requested from is
     * no longer a member of the cluster, as no session state will then be received from it.
     *
     * @param beforeSendTime Start instant of the operation, measured with {@link System#nanoTime()}
     * @param member         The member the session state was requested from, or {@code null} to wait without checking
     *                           the membership
     */
    protected void waitForSendAllSessions(long beforeSendTime, Member member) {
        long reqStart = System.nanoTime();
        boolean isTimeout = false;
        boolean memberLeft = false;
        if (getStateTransferTimeout() > 0) {
            // wait that state is transferred with timeout check
            do {
                try {
                    Thread.sleep(100);
                } catch (Exception ignore) {
                    // Ignore
                }
                isTimeout = (System.nanoTime() - reqStart) > TimeUnit.SECONDS.toNanos(getStateTransferTimeout());
                memberLeft = !getStateTransferred() && !isClusterMember(member);
            } while ((!getStateTransferred()) && (!isTimeout) && (!isNoContextManagerReceived()) && (!memberLeft));
        } else {
            if (getStateTransferTimeout() == -1) {
                // wait that state is transferred
                do {
                    try {
                        Thread.sleep(100);
                    } catch (Exception ignore) {
                        // Ignore
                    }
                    memberLeft = !getStateTransferred() && !isClusterMember(member);
                } while ((!getStateTransferred()) && (!isNoContextManagerReceived()) && (!memberLeft));
            }
        }
        long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beforeSendTime);
        // Report the wall clock time captured when the request was created so that the date matches the timestamp of
        // the request even if the system clock has changed since
        Date startDate = new Date(stateTransferRequestTime);
        if (isTimeout) {
            if (enableStatistics) {
                counterNoStateTransferred.incrementAndGet();
            }
            log.error(sm.getString("deltaManager.noSessionState", getName(), startDate,
                    Long.valueOf(duration)));
        } else if (memberLeft && !getStateTransferred()) {
            // The state may have arrived after the member was found to be gone
            if (enableStatistics) {
                counterNoStateTransferred.incrementAndGet();
            }
            log.warn(sm.getString("deltaManager.memberLeftBeforeSessionState", getName(), member, startDate,
                    Long.valueOf(duration)));
        } else if (isNoContextManagerReceived()) {
            if (log.isWarnEnabled()) {
                log.warn(sm.getString("deltaManager.noContextManager", getName(), startDate,
                        Long.valueOf(duration)));
            }
        } else {
            if (log.isInfoEnabled()) {
                log.info(sm.getString("deltaManager.sessionReceived", getName(), startDate,
                        Long.valueOf(duration)));
            }
        }
    }

    /**
     * Stop this component and implement the requirements of
     * {@link org.apache.catalina.util.LifecycleBase#stopInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void stopInternal() throws LifecycleException {

        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.stopped", getName()));
        }

        setState(LifecycleState.STOPPING);

        // Expire all active sessions
        if (log.isInfoEnabled()) {
            log.info(sm.getString("deltaManager.expireSessions", getName()));
        }
        Session[] sessions = findSessions();
        for (Session value : sessions) {
            DeltaSession session = (DeltaSession) value;
            if (!session.isValid()) {
                continue;
            }
            try {
                session.expire(true, isExpireSessionsOnShutdown());
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
            }
        }

        // Require a new random number generator if we are restarted
        super.stopInternal();
    }

    // -------------------------------------------------------- Replication
    // Methods

    @Override
    public void messageDataReceived(ClusterMessage cmsg) {
        if (cmsg instanceof SessionMessage) {
            SessionMessage msg = (SessionMessage) cmsg;
            switch (msg.getEventType()) {
                case SessionMessage.EVT_GET_ALL_SESSIONS:
                case SessionMessage.EVT_SESSION_CREATED:
                case SessionMessage.EVT_SESSION_EXPIRED:
                case SessionMessage.EVT_SESSION_ACCESSED:
                case SessionMessage.EVT_SESSION_DELTA:
                case SessionMessage.EVT_CHANGE_SESSION_ID:
                    synchronized (receivedMessageQueue) {
                        if (receiverQueue) {
                            receivedMessageQueue.add(msg);
                            return;
                        }
                    }
                    break;
                default:
                    // we didn't queue, do nothing
                    break;
            } // switch

            messageReceived(msg, msg.getAddress());
        }
    }

    @Override
    public ClusterMessage requestCompleted(String sessionId) {
        return requestCompleted(sessionId, false);
    }

    /**
     * When the request has been completed, the replication valve will notify the manager, and the manager will decide
     * whether any replication is needed or not. If there is a need for replication, the manager will create a session
     * message and that will be replicated. The cluster determines where it gets sent. Session expiration also calls
     * this method, but with expires == true.
     *
     * @param sessionId - the sessionId that just completed.
     * @param expires   - whether this method has been called during session expiration
     *
     * @return a SessionMessage to be sent,
     */
    public ClusterMessage requestCompleted(String sessionId, boolean expires) {
        DeltaSession session;
        SessionMessage msg = null;
        try {
            session = (DeltaSession) findSession(sessionId);
            if (session == null) {
                // A parallel request has called session.invalidate() which has
                // removed the session from the Manager.
                return null;
            }
            if (session.isDirty()) {
                if (enableStatistics) {
                    counterSend_EVT_SESSION_DELTA.incrementAndGet();
                }
                msg = new SessionMessageImpl(getName(), SessionMessage.EVT_SESSION_DELTA, session.getDiff(), sessionId,
                        sessionId + "-" + System.currentTimeMillis());
            }
        } catch (IOException ioe) {
            log.error(sm.getString("deltaManager.createMessage.unableCreateDeltaRequest", sessionId), ioe);
            return null;
        }
        if (msg == null) {
            if (!expires && !session.isPrimarySession()) {
                if (enableStatistics) {
                    counterSend_EVT_SESSION_ACCESSED.incrementAndGet();
                }
                msg = new SessionMessageImpl(getName(), SessionMessage.EVT_SESSION_ACCESSED, null, sessionId,
                        sessionId + "-" + System.currentTimeMillis());
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("deltaManager.createMessage.accessChangePrimary", getName(), sessionId));
                }
            }
        } else { // log only outside synch block!
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.createMessage.delta", getName(), sessionId));
            }
        }
        if (!expires) {
            session.setPrimarySession(true);
        }
        // check to see if we need to send out an access message
        if (!expires && (msg == null)) {
            long replDelta = System.nanoTime() - session.getLastTimeReplicatedNanos();
            if (session.getMaxInactiveInterval() > 0 &&
                    replDelta > TimeUnit.SECONDS.toNanos(session.getMaxInactiveInterval())) {
                if (enableStatistics) {
                    counterSend_EVT_SESSION_ACCESSED.incrementAndGet();
                }
                msg = new SessionMessageImpl(getName(), SessionMessage.EVT_SESSION_ACCESSED, null, sessionId,
                        sessionId + "-" + System.currentTimeMillis());
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("deltaManager.createMessage.access", getName(), sessionId));
                }
            }
        }

        // update last replicated time
        if (msg != null) {
            msg.setTimestamp(session.updateLastTimeReplicated());
        }
        return msg;
    }

    /**
     * Reset manager statistics
     */
    public synchronized void resetStatistics() {
        setProcessingTime(0);
        expiredSessions.set(0);
        synchronized (sessionCreationTiming) {
            sessionCreationTiming.clear();
            while (sessionCreationTiming.size() < TIMING_STATS_CACHE_SIZE) {
                sessionCreationTiming.add(null);
            }
        }
        synchronized (sessionExpirationTiming) {
            sessionExpirationTiming.clear();
            while (sessionExpirationTiming.size() < TIMING_STATS_CACHE_SIZE) {
                sessionExpirationTiming.add(null);
            }
        }
        rejectedSessions = 0;
        sessionReplaceCounter.set(0);
        counterNoStateTransferred.set(0);
        setMaxActive(getActiveSessions());
        counterReceive_EVT_ALL_SESSION_DATA.set(0);
        counterReceive_EVT_GET_ALL_SESSIONS.set(0);
        counterReceive_EVT_SESSION_ACCESSED.set(0);
        counterReceive_EVT_SESSION_CREATED.set(0);
        counterReceive_EVT_SESSION_DELTA.set(0);
        counterReceive_EVT_SESSION_EXPIRED.set(0);
        counterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE.set(0);
        counterReceive_EVT_CHANGE_SESSION_ID.set(0);
        counterSend_EVT_ALL_SESSION_DATA.set(0);
        counterSend_EVT_GET_ALL_SESSIONS.set(0);
        counterSend_EVT_SESSION_ACCESSED.set(0);
        counterSend_EVT_SESSION_CREATED.set(0);
        counterSend_EVT_SESSION_DELTA.set(0);
        counterSend_EVT_SESSION_EXPIRED.set(0);
        counterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE.set(0);
        counterSend_EVT_CHANGE_SESSION_ID.set(0);

    }

    // -------------------------------------------------------- expire

    /**
     * send session expired to other cluster nodes
     *
     * @param id session id
     */
    protected void sessionExpired(String id) {
        if (cluster.getMembers().length > 0) {
            if (enableStatistics) {
                counterSend_EVT_SESSION_EXPIRED.incrementAndGet();
            }
            SessionMessage msg = new SessionMessageImpl(getName(), SessionMessage.EVT_SESSION_EXPIRED, null, id,
                    id + "-EXPIRED-MSG");
            msg.setTimestamp(System.currentTimeMillis());
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.createMessage.expire", getName(), id));
            }
            send(msg);
        }
    }

    /**
     * Expire all find sessions.
     */
    public void expireAllLocalSessions() {
        Session[] sessions = findSessions();
        int expireDirect = 0;
        int expireIndirect = 0;

        long timeNow = 0;
        long start = System.nanoTime();
        if (log.isTraceEnabled()) {
            timeNow = System.currentTimeMillis();
            log.trace("Start expire all sessions " + getName() + " at " + timeNow + " sessioncount " + sessions.length);
        }
        for (Session value : sessions) {
            if (value instanceof DeltaSession) {
                DeltaSession session = (DeltaSession) value;
                if (session.isPrimarySession()) {
                    if (session.isValid()) {
                        session.expire();
                        expireDirect++;
                    } else {
                        expireIndirect++;
                    } // end if
                } // end if
            } // end if
        } // for
        if (log.isTraceEnabled()) {
            long timeEnd = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            log.trace("End expire sessions " + getName() + " expire processingTime " + timeEnd +
                    " expired direct sessions: " + expireDirect + " expired direct sessions: " + expireIndirect);
        }
    }

    @Override
    public String[] getInvalidatedSessions() {
        return EMPTY_STRING_ARRAY;
    }

    // -------------------------------------------------------- message receive

    /**
     * This method is called by the received thread when a SessionMessage has been received from one of the other nodes
     * in the cluster.
     *
     * @param msg    - the message received
     * @param sender - the sender of the message, this is used if we receive a EVT_GET_ALL_SESSION message, so that we
     *                   only reply to the requesting node
     */
    protected void messageReceived(SessionMessage msg, Member sender) {
        Thread currentThread = Thread.currentThread();
        ClassLoader contextLoader = currentThread.getContextClassLoader();
        try {

            ClassLoader[] loaders = getClassLoaders();
            currentThread.setContextClassLoader(loaders[0]);
            if (log.isTraceEnabled()) {
                log.trace(sm.getString("deltaManager.receiveMessage.eventType", getName(), msg.getEventTypeString(),
                        sender));
            }

            switch (msg.getEventType()) {
                case SessionMessage.EVT_GET_ALL_SESSIONS:
                    handleGET_ALL_SESSIONS(msg, sender);
                    break;
                case SessionMessage.EVT_ALL_SESSION_DATA:
                    handleALL_SESSION_DATA(msg, sender);
                    break;
                case SessionMessage.EVT_ALL_SESSION_TRANSFERCOMPLETE:
                    handleALL_SESSION_TRANSFERCOMPLETE(msg, sender);
                    break;
                case SessionMessage.EVT_SESSION_CREATED:
                    handleSESSION_CREATED(msg, sender);
                    break;
                case SessionMessage.EVT_SESSION_EXPIRED:
                    handleSESSION_EXPIRED(msg, sender);
                    break;
                case SessionMessage.EVT_SESSION_ACCESSED:
                    handleSESSION_ACCESSED(msg, sender);
                    break;
                case SessionMessage.EVT_SESSION_DELTA:
                    handleSESSION_DELTA(msg, sender);
                    break;
                case SessionMessage.EVT_CHANGE_SESSION_ID:
                    handleCHANGE_SESSION_ID(msg, sender);
                    break;
                case SessionMessage.EVT_ALL_SESSION_NOCONTEXTMANAGER:
                    handleALL_SESSION_NOCONTEXTMANAGER(msg, sender);
                    break;
                default:
                    // we didn't recognize the message type, do nothing
                    break;
            } // switch
        } catch (Exception e) {
            log.error(sm.getString("deltaManager.receiveMessage.error", getName()), e);
        } finally {
            currentThread.setContextClassLoader(contextLoader);
        }
    }

    // -------------------------------------------------------- message receiver handler


    /**
     * handle receive session state is complete transferred
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     */
    protected void handleALL_SESSION_TRANSFERCOMPLETE(SessionMessage msg, Member sender) {
        if (enableStatistics) {
            counterReceive_EVT_ALL_SESSION_TRANSFERCOMPLETE.incrementAndGet();
        }
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.transfercomplete", getName(), sender.getHost(),
                    Integer.valueOf(sender.getPort())));
        }
        stateTransferCreateSendTime = msg.getTimestamp();
        stateTransferred = true;
    }

    /**
     * handle receive session delta
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws IOException            IO error with serialization
     * @throws ClassNotFoundException Serialization error
     */
    protected void handleSESSION_DELTA(SessionMessage msg, Member sender) throws IOException, ClassNotFoundException {
        if (enableStatistics) {
            counterReceive_EVT_SESSION_DELTA.incrementAndGet();
        }
        byte[] delta = msg.getSession();
        DeltaSession session = (DeltaSession) findSession(msg.getSessionID());
        if (session == null) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.receiveMessage.delta.unknown", getName(), msg.getSessionID()));
            }
        } else {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.receiveMessage.delta", getName(), msg.getSessionID()));
            }

            session.deserializeAndExecuteDeltaRequest(delta);
        }
    }

    /**
     * handle receive session is access at other node ( primary session is now false)
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws IOException Propagated IO error
     */
    protected void handleSESSION_ACCESSED(SessionMessage msg, Member sender) throws IOException {
        if (enableStatistics) {
            counterReceive_EVT_SESSION_ACCESSED.incrementAndGet();
        }
        DeltaSession session = (DeltaSession) findSession(msg.getSessionID());
        if (session != null) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.receiveMessage.accessed", getName(), msg.getSessionID()));
            }
            session.access();
            session.setPrimarySession(false);
            session.endAccess();
        }
    }

    /**
     * handle receive session is expired at other node ( expire session also here)
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws IOException Propagated IO error
     */
    protected void handleSESSION_EXPIRED(SessionMessage msg, Member sender) throws IOException {
        if (enableStatistics) {
            counterReceive_EVT_SESSION_EXPIRED.incrementAndGet();
        }
        DeltaSession session = (DeltaSession) findSession(msg.getSessionID());
        if (session != null) {
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("deltaManager.receiveMessage.expired", getName(), msg.getSessionID()));
            }
            session.expire(notifySessionListenersOnReplication, false);
        }
    }

    /**
     * handle receive new session is created at other node (create backup - primary false)
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     */
    protected void handleSESSION_CREATED(SessionMessage msg, Member sender) {
        if (enableStatistics) {
            counterReceive_EVT_SESSION_CREATED.incrementAndGet();
        }
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.createNewSession", getName(), msg.getSessionID()));
        }
        DeltaSession session = (DeltaSession) createEmptySession();
        session.setValid(true);
        session.setPrimarySession(false);
        session.setCreationTime(msg.getTimestamp());
        // use container maxInactiveInterval so that session will expire correctly
        // in case of primary transfer
        session.setMaxInactiveInterval(getContext().getSessionTimeout() * 60, false);
        session.access();
        session.setId(msg.getSessionID(), notifySessionListenersOnReplication);
        session.endAccess();

    }

    /**
     * Handle receive sessions from other node ( restart )
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws ClassNotFoundException Serialization error
     * @throws IOException            IO error with serialization
     */
    protected void handleALL_SESSION_DATA(SessionMessage msg, Member sender)
            throws ClassNotFoundException, IOException {
        if (enableStatistics) {
            counterReceive_EVT_ALL_SESSION_DATA.incrementAndGet();
        }
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.allSessionDataBegin", getName()));
        }
        byte[] data = msg.getSession();
        deserializeSessions(data);
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.allSessionDataAfter", getName()));
        }
    }

    /**
     * Handle a get all sessions message from another node. Depending on {@link #sendAllSessions}, sessions are either
     * sent in a single message or in batches. Sending is complete when this method exits.
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws IOException IO error sending messages
     */
    protected void handleGET_ALL_SESSIONS(SessionMessage msg, Member sender) throws IOException {
        if (enableStatistics) {
            counterReceive_EVT_GET_ALL_SESSIONS.incrementAndGet();
        }
        // get a list of all the session from this manager
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.unloadingBegin", getName()));
        }
        // Write the number of active sessions, followed by the details
        // get all sessions and serialize without sync
        Session[] currentSessions = findSessions();
        long findSessionTimestamp = System.currentTimeMillis();
        if (isSendAllSessions()) {
            sendSessions(sender, currentSessions, findSessionTimestamp);
        } else {
            // send sessions in batches
            int remain = currentSessions.length;
            for (int i = 0; i < currentSessions.length; i += getSendAllSessionsSize()) {
                int len = i + getSendAllSessionsSize() > currentSessions.length ? currentSessions.length - i :
                        getSendAllSessionsSize();
                Session[] sendSessions = new Session[len];
                System.arraycopy(currentSessions, i, sendSessions, 0, len);
                sendSessions(sender, sendSessions, findSessionTimestamp);
                remain = remain - len;
                if (getSendAllSessionsWaitTime() > 0 && remain > 0) {
                    try {
                        Thread.sleep(getSendAllSessionsWaitTime());
                    } catch (Exception ignore) {
                        // Ignore
                    }
                }
            }
        }

        SessionMessage newmsg = new SessionMessageImpl(name, SessionMessage.EVT_ALL_SESSION_TRANSFERCOMPLETE, null,
                "SESSION-STATE-TRANSFERRED", "SESSION-STATE-TRANSFERRED" + getName());
        newmsg.setTimestamp(findSessionTimestamp);
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.createMessage.allSessionTransferred", getName()));
        }
        if (enableStatistics) {
            counterSend_EVT_ALL_SESSION_TRANSFERCOMPLETE.incrementAndGet();
        }
        cluster.send(newmsg, sender);
    }

    /**
     * handle receive change sessionID at other node
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     *
     * @throws IOException IO error with serialization
     */
    protected void handleCHANGE_SESSION_ID(SessionMessage msg, Member sender) throws IOException {
        if (enableStatistics) {
            counterReceive_EVT_CHANGE_SESSION_ID.incrementAndGet();
        }
        DeltaSession session = (DeltaSession) findSession(msg.getSessionID());
        if (session != null) {
            String newSessionID = deserializeSessionId(msg.getSession());
            session.setPrimarySession(false);
            // change session id
            changeSessionId(session, newSessionID, notifySessionListenersOnReplication,
                    notifyContainerListenersOnReplication);
        }
    }

    /**
     * handle receive no context manager.
     *
     * @param msg    Session message
     * @param sender Member which sent the message
     */
    protected void handleALL_SESSION_NOCONTEXTMANAGER(SessionMessage msg, Member sender) {
        if (enableStatistics) {
            counterReceive_EVT_ALL_SESSION_NOCONTEXTMANAGER.incrementAndGet();
        }
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.noContextManager", getName(), sender.getHost(),
                    Integer.valueOf(sender.getPort())));
        }
        noContextManagerReceived = true;
    }

    /**
     * send a block of session to sender
     *
     * @param sender          Sender member
     * @param currentSessions Sessions to send
     * @param sendTimestamp   Timestamp
     *
     * @throws IOException IO error sending messages
     */
    protected void sendSessions(Member sender, Session[] currentSessions, long sendTimestamp) throws IOException {
        byte[] data = serializeSessions(currentSessions);
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.receiveMessage.unloadingAfter", getName()));
        }
        SessionMessage newmsg = new SessionMessageImpl(name, SessionMessage.EVT_ALL_SESSION_DATA, data, "SESSION-STATE",
                "SESSION-STATE-" + getName());
        newmsg.setTimestamp(sendTimestamp);
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaManager.createMessage.allSessionData", getName()));
        }
        if (enableStatistics) {
            counterSend_EVT_ALL_SESSION_DATA.incrementAndGet();
        }
        int sendOptions = Channel.SEND_OPTIONS_SYNCHRONIZED_ACK | Channel.SEND_OPTIONS_USE_ACK;
        cluster.send(newmsg, sender, sendOptions);
    }

    @Override
    public ClusterManager cloneFromTemplate() {
        DeltaManager result = new DeltaManager();
        clone(result);
        result.enableStatistics = enableStatistics;
        result.expireSessionsOnShutdown = expireSessionsOnShutdown;
        result.notifySessionListenersOnReplication = notifySessionListenersOnReplication;
        result.notifyContainerListenersOnReplication = notifyContainerListenersOnReplication;
        result.stateTransferTimeout = stateTransferTimeout;
        result.sendAllSessions = sendAllSessions;
        result.sendAllSessionsSize = sendAllSessionsSize;
        result.sendAllSessionsWaitTime = sendAllSessionsWaitTime;
        result.stateTimestampDrop = stateTimestampDrop;
        return result;
    }
}
