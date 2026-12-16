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

import java.io.Externalizable;
import java.io.IOException;
import java.io.NotSerializableException;
import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.io.WriteAbortedException;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.catalina.Manager;
import org.apache.catalina.SessionListener;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.ha.ClusterManager;
import org.apache.catalina.ha.ClusterMessage;
import org.apache.catalina.ha.ClusterSession;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.session.StandardSession;
import org.apache.catalina.tribes.io.ReplicationStream;
import org.apache.catalina.tribes.tipis.ReplicatedMapEntry;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.collections.SynchronizedStack;
import org.apache.tomcat.util.res.StringManager;

/**
 * Similar to the StandardSession except that this session will keep track of deltas during a request.
 */
public class DeltaSession extends StandardSession implements Externalizable, ClusterSession, ReplicatedMapEntry {

    /**
     * The logger for this class.
     */
    public static final Log log = LogFactory.getLog(DeltaSession.class);

    /**
     * The string manager for this package.
     */
    protected static final StringManager sm = StringManager.getManager(DeltaSession.class);

    // ----------------------------------------------------- Instance Variables

    /**
     * only the primary session will expire, or be able to expire due to inactivity. This is set to false as soon as I
     * receive this session over the wire in a session message. That means that someone else has made a request on
     * another server.
     */
    private transient boolean isPrimarySession = true;

    /**
     * The delta request contains all the action info
     */
    private transient DeltaRequest deltaRequest = null;

    /**
     * Last time the session was replicated, used for distributed expiring of session, in epoch milliseconds as
     * required by the {@link ReplicatedMapEntry} contract.
     */
    private transient volatile long lastTimeReplicated = System.currentTimeMillis();

    /**
     * Last time the session was replicated, measured with {@link System#nanoTime()}. The checks that decide when access
     * replication is due measure from it.
     */
    private transient volatile long lastTimeReplicatedNanos = System.nanoTime();


    /**
     * Write lock used to protect local delta operations.
     */
    protected final Lock diffLock = new ReentrantLock();

    /**
     * Lock used to protect delta receive operations
     */
    private final Lock receiveLock = new ReentrantLock();

    private long version;

    // ----------------------------------------------------------- Constructors

    /**
     * Default constructor required by {@link java.io.Externalizable}.
     */
    public DeltaSession() {
        this(null);
    }

    /**
     * Construct a new Session associated with the specified Manager.
     *
     * @param manager The manager with which this Session is associated
     */
    public DeltaSession(Manager manager) {
        super(manager);
        boolean recordAllActions =
                manager instanceof ClusterManagerBase && ((ClusterManagerBase) manager).isRecordAllActions();
        deltaRequest = createRequest(getIdInternal(), recordAllActions);
    }

    private DeltaRequest createRequest() {
        return createRequest(null, false);
    }

    /**
     * Create a DeltaRequest instance. This protected method enables subclasses to override and use custom DeltaRequest
     * implementations.
     *
     * @param sessionId        Session identifier
     * @param recordAllActions Record all actions, including duplicates
     *
     * @return New DeltaRequest instance
     */
    protected DeltaRequest createRequest(String sessionId, boolean recordAllActions) {
        return new DeltaRequest(sessionId, recordAllActions);
    }

    // ----------------------------------------------------- ReplicatedMapEntry

    @Override
    public boolean isDirty() {
        return deltaRequest.getSize() > 0;
    }

    @Override
    public boolean isDiffable() {
        return true;
    }

    @Override
    public byte[] getDiff() throws IOException {
        SynchronizedStack<DeltaRequest> deltaRequestPool = null;
        DeltaRequest newDeltaRequest;

        if (manager instanceof ClusterManagerBase) {
            deltaRequestPool = ((ClusterManagerBase) manager).getDeltaRequestPool();
            newDeltaRequest = deltaRequestPool.pop();
            if (newDeltaRequest == null) {
                newDeltaRequest = createRequest(null, ((ClusterManagerBase) manager).isRecordAllActions());
            }
        } else {
            newDeltaRequest = createRequest();
        }

        DeltaRequest oldDeltaRequest = replaceDeltaRequest(newDeltaRequest);

        byte[] result = oldDeltaRequest.serialize();

        if (deltaRequestPool != null) {
            // Only need to reset the old request if it is going to be pooled.
            // Otherwise let GC do its thing.
            oldDeltaRequest.reset();
            deltaRequestPool.push(oldDeltaRequest);
        }

        return result;
    }

    /**
     * Get the class loaders used for deserialization.
     *
     * @return Class loaders or {@code null} if none available
     */
    public ClassLoader[] getClassLoaders() {
        if (manager instanceof ClusterManagerBase) {
            return ((ClusterManagerBase) manager).getClassLoaders();
        } else if (manager instanceof ManagerBase) {
            ManagerBase mb = (ManagerBase) manager;
            return ClusterManagerBase.getClassLoaders(mb.getContext());
        }
        return null;
    }

    @Override
    public void applyDiff(byte[] diff, int offset, int length) throws IOException, ClassNotFoundException {
        Thread currentThread = Thread.currentThread();
        ClassLoader contextLoader = currentThread.getContextClassLoader();
        /*
         * Listeners may be called so a separate DeltaRequest and lock are used to avoid a possible deadlock with the
         * session lock and diff lock.
         */
        receiveLock.lock();
        try {
            DeltaRequest request = obtainRequest();
            try (ObjectInputStream stream = ((ClusterManager) getManager()).getReplicationStream(diff, offset, length)) {
                ClassLoader[] loaders = getClassLoaders();
                if (loaders != null && loaders.length > 0) {
                    currentThread.setContextClassLoader(loaders[0]);
                }
                request.readExternal(stream);
                request.execute(this, ((ClusterManager) getManager()).isNotifyListenersOnReplication());
            } finally {
                currentThread.setContextClassLoader(contextLoader);
                releaseRequest(request);
            }
        } finally {
            receiveLock.unlock();
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation is a NO-OP. The diff is reset in {@link #getDiff()}.
     */
    @Override
    public void resetDiff() {
        resetDeltaRequest();
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation is a NO-OP. Any required locking takes place in the methods that make modifications.
     */
    @Override
    public void lock() {
        // NO-OP
    }

    /**
     * {@inheritDoc}
     * <p>
     * This implementation is a NO-OP. Any required unlocking takes place in the methods that make modifications.
     */
    @Override
    public void unlock() {
        // NO-OP
    }

    /**
     * Lock during serialization.
     */
    private void lockInternal() {
        diffLock.lock();
    }

    /**
     * Unlock after serialization.
     */
    private void unlockInternal() {
        diffLock.unlock();
    }

    @Override
    public void setOwner(Object owner) {
        if (owner instanceof ClusterManager && getManager() == null) {
            ClusterManager cm = (ClusterManager) owner;
            this.setManager(cm);
            this.setValid(true);
            this.setPrimarySession(false);
            this.access();
            this.resetDeltaRequest();
            this.endAccess();
        }
    }

    @Override
    public boolean isAccessReplicate() {
        long replDelta = System.nanoTime() - lastTimeReplicatedNanos;
        int maxInactiveInterval = getMaxInactiveInterval();
        return maxInactiveInterval > 0 && replDelta > TimeUnit.SECONDS.toNanos(maxInactiveInterval);
    }

    @Override
    public void accessEntry() {
        this.access();
        this.setPrimarySession(false);
        this.endAccess();
    }

    // ----------------------------------------------------- Session Properties

    @Override
    public boolean isPrimarySession() {
        return isPrimarySession;
    }

    @Override
    public void setPrimarySession(boolean primarySession) {
        this.isPrimarySession = primarySession;
    }


    @Override
    public void setId(String id, boolean notify) {
        super.setId(id, notify);
        lockInternal();
        try {
            deltaRequest.setSessionId(getIdInternal());
        } finally {
            unlockInternal();
        }
    }


    @Override
    public void setId(String id) {
        setId(id, true);
    }


    @Override
    public void setMaxInactiveInterval(int interval) {
        this.setMaxInactiveInterval(interval, true);
    }


    /**
     * Set the maximum inactive interval.
     *
     * @param interval        Max inactive interval in seconds
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void setMaxInactiveInterval(int interval, boolean addDeltaRequest) {
        super.maxInactiveInterval = interval;
        if (addDeltaRequest) {
            lockInternal();
            try {
                deltaRequest.setMaxInactiveInterval(interval);
            } finally {
                unlockInternal();
            }
        }
    }

    @Override
    public void setNew(boolean isNew) {
        setNew(isNew, true);
    }

    /**
     * Set the new flag.
     *
     * @param isNew           New flag value
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void setNew(boolean isNew, boolean addDeltaRequest) {
        super.setNew(isNew);
        if (addDeltaRequest) {
            lockInternal();
            try {
                deltaRequest.setNew(isNew);
            } finally {
                unlockInternal();
            }
        }
    }

    @Override
    public void setPrincipal(Principal principal) {
        setPrincipal(principal, true);
    }

    /**
     * Set the session principal.
     *
     * @param principal       Session principal
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void setPrincipal(Principal principal, boolean addDeltaRequest) {
        lockInternal();
        try {
            super.setPrincipal(principal);
            if (addDeltaRequest) {
                deltaRequest.setPrincipal(principal);
            }
        } finally {
            unlockInternal();
        }
    }

    @Override
    public void setAuthType(String authType) {
        setAuthType(authType, true);
    }

    /**
     * Set the authentication type.
     *
     * @param authType        Authentication type
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void setAuthType(String authType, boolean addDeltaRequest) {
        lockInternal();
        try {
            super.setAuthType(authType);
            if (addDeltaRequest) {
                deltaRequest.setAuthType(authType);
            }
        } finally {
            unlockInternal();
        }
    }

    @Override
    public boolean isValid() {
        if (!this.isValid) {
            return false;
        }
        if (this.expiring) {
            return true;
        }
        if (ACTIVITY_CHECK && accessCount.get() > 0) {
            return true;
        }
        if (maxInactiveInterval > 0) {
            int timeIdle = (int) (getIdleTimeInternal() / 1000L);
            if (isPrimarySession()) {
                if (timeIdle >= maxInactiveInterval) {
                    expire(true);
                }
            } else {
                if (timeIdle >= (2 * maxInactiveInterval)) {
                    // if the session has been idle twice as long as allowed,
                    // the primary session has probably crashed, and no other
                    // requests are coming in. that is why we do this. otherwise
                    // we would have a memory leak
                    expire(true, false);
                }
            }
        }

        return this.isValid;
    }

    @Override
    public void endAccess() {
        super.endAccess();
        if (manager instanceof ClusterManagerBase) {
            ((ClusterManagerBase) manager).registerSessionAtReplicationValve(this);
        }
    }

    // ------------------------------------------------- Session Public Methods

    @Override
    public void expire(boolean notify) {
        expire(notify, true);
    }

    /**
     * Expire this session.
     *
     * @param notify        Whether to notify session listeners
     * @param notifyCluster Whether to notify the cluster of expiration
     */
    public void expire(boolean notify, boolean notifyCluster) {

        // Check to see if session has already been invalidated.
        // Do not check expiring at this point as expire should not return until
        // isValid is false
        if (!isValid) {
            return;
        }

        /*
         * Obtaining and sending the final delta below takes the delta lock. That must not happen while the session
         * monitor is held: code that runs while the delta lock is held, in particular the listener notifications
         * triggered by StandardSession's attribute methods, may enter methods that take the session monitor, and the
         * two orders would deadlock the two threads. The delta is therefore captured and sent before synchronizing.
         * Concurrent expirations of the same session may then duplicate this message, which receivers handle
         * harmlessly (a delta for an unknown session is ignored). The expired notification below remains under the
         * monitor so it is sent only once.
         */
        String expiredId = getIdInternal();

        if (notifyCluster && expiredId != null && manager instanceof DeltaManager) {
            DeltaManager dmanager = (DeltaManager) manager;
            CatalinaCluster cluster = dmanager.getCluster();
            ClusterMessage msg = dmanager.requestCompleted(expiredId, true);
            if (msg != null) {
                cluster.send(msg);
            }
        }

        synchronized (this) {
            // Check again, now we are inside the sync so this code only runs once
            // Double check locking - isValid needs to be volatile
            if (!isValid) {
                return;
            }

            if (manager == null) {
                return;
            }

            super.expire(notify);

            if (notifyCluster) {
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("deltaSession.notifying", ((ClusterManager) manager).getName(),
                            Boolean.valueOf(isPrimarySession()), expiredId));
                }
                if (manager instanceof DeltaManager) {
                    ((DeltaManager) manager).sessionExpired(expiredId);
                }
            }
        }
    }

    @Override
    public void recycle() {
        lockInternal();
        try {
            super.recycle();
            deltaRequest.clear();
        } finally {
            unlockInternal();
        }
    }


    @Override
    public String toString() {
        return "DeltaSession[" + id + ']';
    }

    @Override
    public void addSessionListener(SessionListener listener) {
        addSessionListener(listener, true);
    }

    /**
     * Add a session listener.
     *
     * @param listener        Session listener to add
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void addSessionListener(SessionListener listener, boolean addDeltaRequest) {
        lockInternal();
        try {
            super.addSessionListener(listener);
            if (addDeltaRequest && listener instanceof ReplicatedSessionListener) {
                deltaRequest.addSessionListener(listener);
            }
        } finally {
            unlockInternal();
        }
    }

    @Override
    public void removeSessionListener(SessionListener listener) {
        removeSessionListener(listener, true);
    }

    /**
     * Remove a session listener.
     *
     * @param listener        Session listener to remove
     * @param addDeltaRequest Whether to add a delta request entry
     */
    public void removeSessionListener(SessionListener listener, boolean addDeltaRequest) {
        lockInternal();
        try {
            super.removeSessionListener(listener);
            if (addDeltaRequest && listener instanceof ReplicatedSessionListener) {
                deltaRequest.removeSessionListener(listener);
            }
        } finally {
            unlockInternal();
        }
    }


    // ------------------------------------------------ Session Package Methods

    @Override
    public void readExternal(ObjectInput in) throws IOException, ClassNotFoundException {
        lockInternal();
        try {
            readObjectData(in);
        } finally {
            unlockInternal();
        }
    }


    @Override
    public void readObjectData(ObjectInputStream stream) throws ClassNotFoundException, IOException {
        doReadObject((ObjectInput) stream);
    }

    /**
     * Read object data from the given input stream.
     *
     * @param stream Input stream to read from
     *
     * @throws ClassNotFoundException If a class is not found
     * @throws IOException            If an I/O error occurs
     */
    public void readObjectData(ObjectInput stream) throws ClassNotFoundException, IOException {
        doReadObject(stream);
    }

    @Override
    public void writeObjectData(ObjectOutputStream stream) throws IOException {
        writeObjectData((ObjectOutput) stream);
    }

    /**
     * Write object data to the given output stream.
     *
     * @param stream Output stream to write to
     *
     * @throws IOException If an I/O error occurs
     */
    public void writeObjectData(ObjectOutput stream) throws IOException {
        doWriteObject(stream);
    }

    /**
     * Reset the delta request, clearing all recorded actions.
     */
    public void resetDeltaRequest() {
        lockInternal();
        try {
            deltaRequest.reset();
            deltaRequest.setSessionId(getIdInternal());
        } finally {
            unlockInternal();
        }
    }

    /**
     * Get the request.
     *
     * @return the request
     *
     * @deprecated Unused. This method will be removed in Tomcat 12.
     */
    @Deprecated
    public DeltaRequest getDeltaRequest() {
        return deltaRequest;
    }

    /**
     * Replace the existing deltaRequest with the provided replacement.
     *
     * @param deltaRequest The new deltaRequest. Expected to be either a newly created object or an instance that has
     *                         been reset.
     *
     * @return The old deltaRequest
     */
    DeltaRequest replaceDeltaRequest(DeltaRequest deltaRequest) {
        lockInternal();
        try {
            DeltaRequest oldDeltaRequest = this.deltaRequest;
            this.deltaRequest = deltaRequest;
            this.deltaRequest.setSessionId(getIdInternal());
            return oldDeltaRequest;
        } finally {
            unlockInternal();
        }
    }


    /**
     * Deserialize a delta request and execute its actions on this session.
     *
     * @param delta Serialized delta request data
     *
     * @throws IOException            If an I/O error occurs
     * @throws ClassNotFoundException If a class is not found
     */
    protected void deserializeAndExecuteDeltaRequest(byte[] delta) throws IOException, ClassNotFoundException {
        if (manager instanceof ClusterManagerBase) {
            /*
             * Listeners may be called so a separate DeltaRequest and lock are used to avoid a possible deadlock with
             * the session lock and diff lock.
             */
            receiveLock.lock();
            try {
                DeltaRequest request = obtainRequest();
                try {
                    ReplicationStream ois = ((ClusterManagerBase) manager).getReplicationStream(delta);
                    request.readExternal(ois);
                    ois.close();
                    // Listeners may be called so the diff lock must not be held
                    request.execute(this, ((ClusterManagerBase) manager).isNotifyListenersOnReplication());
                    setPrimarySession(false);
                } finally {
                    releaseRequest(request);
                }
            } finally {
                receiveLock.unlock();
            }
        }
    }


    /**
     * Obtain a request, not associated with this session, to read and execute received changes with.
     */
    private DeltaRequest obtainRequest() {
        DeltaRequest request = null;
        if (manager instanceof ClusterManagerBase) {
            ClusterManagerBase cmb = (ClusterManagerBase) manager;
            request = cmb.getDeltaRequestPool().pop();
            if (request == null) {
                request = createRequest(null, cmb.isRecordAllActions());
            }
        } else {
            request = createRequest();
        }
        return request;
    }


    private void releaseRequest(DeltaRequest request) {
        if (manager instanceof ClusterManagerBase) {
            ClusterManagerBase cmb = (ClusterManagerBase) manager;
            request.reset();
            cmb.getDeltaRequestPool().push(request);
        }
    }

    // ------------------------------------------------- HttpSession Properties

    // ----------------------------------------------HttpSession Public Methods

    @Override
    public void removeAttribute(String name, boolean notify) {
        removeAttribute(name, notify, true);
    }

    /**
     * Remove an attribute from this session.
     *
     * @param name            Attribute name
     * @param notify          Whether to notify listeners
     * @param addDeltaRequest Whether to add a delta request entry
     *
     * @throws IllegalStateException If this session is no longer valid
     */
    public void removeAttribute(String name, boolean notify, boolean addDeltaRequest) {
        // Validate our current state
        if (!isValid()) {
            throw new IllegalStateException(sm.getString("standardSession.removeAttribute.ise"));
        }
        removeAttributeInternal(name, notify, addDeltaRequest);
    }

    @Override
    public void setAttribute(String name, Object value) {
        setAttribute(name, value, true, true);
    }

    /**
     * Set an attribute on this session.
     *
     * @param name            Attribute name
     * @param value           Attribute value
     * @param notify          Whether to notify listeners
     * @param addDeltaRequest Whether to add a delta request entry
     *
     * @throws IllegalArgumentException If name is null
     */
    public void setAttribute(String name, Object value, boolean notify, boolean addDeltaRequest) {

        // Name cannot be null
        if (name == null) {
            throw new IllegalArgumentException(sm.getString("standardSession.setAttribute.namenull"));
        }

        // Null value is the same as removeAttribute()
        if (value == null) {
            removeAttribute(name);
            return;
        }

        /*
         * The diff lock must not be held while listeners are called. They run arbitrary application code that may
         * need the session monitor and the session monitor is held when listeners are called from expire().
         */
        super.setAttribute(name, value, notify);
        if (addDeltaRequest) {
            lockInternal();
            try {
                /*
                 * It is possible that the session expires concurrently with the attribute being added. Depending on
                 * the exact timing, one of two things will happen. Either an IllegalStateException will be thrown or
                 * the attribute will be added and then immediately removed from the session. The exception will be
                 * re-thrown. If the attribute is removed, don't update the deltaRequest.
                 *
                 * Record the current value, not the value passed in, so concurrent updates of the same attribute
                 * cannot leave the replica with an older value than the primary.
                 */
                Object current = attributes.get(name);
                if (current != null && !exclude(name, current)) {
                    deltaRequest.setAttribute(name, current);
                }
            } finally {
                unlockInternal();
            }
        }
    }


    @Override
    public void removeNote(String name) {
        removeNote(name, true);
    }

    /**
     * Remove a note from this session.
     *
     * @param name            Note name
     * @param addDeltaRequest Whether to add a delta request entry
     */
    @SuppressWarnings("deprecation")
    public void removeNote(String name, boolean addDeltaRequest) {
        lockInternal();
        try {
            super.removeNote(name);
            if (addDeltaRequest && manager instanceof ManagerBase &&
                    ((ManagerBase) manager).getPersistAuthenticationNotes()) {
                deltaRequest.removeNote(name);
            }
        } finally {
            unlockInternal();
        }
    }


    @Override
    public void setNote(String name, Object value) {
        setNote(name, value, true);
    }

    /**
     * Set a note on this session.
     *
     * @param name            Note name
     * @param value           Note value
     * @param addDeltaRequest Whether to add a delta request entry
     */
@SuppressWarnings("deprecation")
    public void setNote(String name, Object value, boolean addDeltaRequest) {

        if (value == null) {
            removeNote(name, addDeltaRequest);
            return;
        }

        lockInternal();
        try {
            super.setNote(name, value);
            if (addDeltaRequest && manager instanceof ManagerBase &&
                    ((ManagerBase) manager).getPersistAuthenticationNotes()) {
                deltaRequest.setNote(name, value);
            }
        } finally {
            unlockInternal();
        }
    }


    // -------------------------------------------- HttpSession Private Methods

    @Override
    protected void doReadObject(ObjectInputStream stream) throws ClassNotFoundException, IOException {
        doReadObject((ObjectInput) stream);
    }

    private void doReadObject(ObjectInput stream) throws ClassNotFoundException, IOException {

        // Deserialize the scalar instance variables (except Manager)
        authType = null; // Transient only
        creationTime = ((Long) stream.readObject()).longValue();
        lastAccessedTime = ((Long) stream.readObject()).longValue();
        maxInactiveInterval = ((Integer) stream.readObject()).intValue();
        isNew = ((Boolean) stream.readObject()).booleanValue();
        isValid = ((Boolean) stream.readObject()).booleanValue();
        thisAccessedTime = ((Long) stream.readObject()).longValue();
        version = ((Long) stream.readObject()).longValue();
        boolean hasPrincipal = stream.readBoolean();
        principal = null;
        if (hasPrincipal) {
            try {
                principal = (Principal) stream.readObject();
            } catch (WriteAbortedException wae) {
                if (!(wae.getCause() instanceof NotSerializableException)) {
                    throw wae;
                }
                String msg = sm.getString("standardSession.principalNotDeserializable", id);
                if (manager.getContext().getLogger().isDebugEnabled()) {
                    manager.getContext().getLogger().debug(msg, wae);
                } else {
                    manager.getContext().getLogger().warn(msg);
                }
            }
        }

        id = (String) stream.readObject();
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaSession.readSession", id));
        }

        Object nextObject = stream.readObject();

        // Compatibility with versions that do not persist the authentication
        // notes
        if (!(nextObject instanceof Integer)) {
            // Not an Integer so the next two objects will be
            // 'expected session ID' and 'saved request'
            if (nextObject != null) {
                notes.put(org.apache.catalina.authenticator.Constants.SESSION_ID_NOTE, nextObject);
            }
            nextObject = stream.readObject();
            if (nextObject != null) {
                notes.put(org.apache.catalina.authenticator.Constants.FORM_REQUEST_NOTE, nextObject);
            }

            // Next object will be the number of attributes
            nextObject = stream.readObject();
        }

        // Deserialize the attribute count and attribute values
        if (attributes == null) {
            attributes = new ConcurrentHashMap<>();
        }
        int n = ((Integer) nextObject).intValue();
        boolean isValidSave = isValid;
        isValid = true;
        for (int i = 0; i < n; i++) {
            String name = (String) stream.readObject();
            final Object value;
            try {
                value = stream.readObject();
            } catch (WriteAbortedException wae) {
                if (wae.getCause() instanceof NotSerializableException) {
                    // Skip non serializable attributes
                    continue;
                }
                throw wae;
            }
            // Handle the case where the filter configuration was changed while
            // the web application was stopped.
            if (exclude(name, value)) {
                continue;
            }
            // ConcurrentHashMap does not allow null keys or values
            if (null != value) {
                attributes.put(name, value);
            }
        }
        isValid = isValidSave;

        // Session listeners
        n = ((Integer) stream.readObject()).intValue();
        if (listeners == null || n > 0) {
            listeners = new ArrayList<>();
        }
        for (int i = 0; i < n; i++) {
            SessionListener listener = (SessionListener) stream.readObject();
            listeners.add(listener);
        }

        if (notes == null) {
            notes = new ConcurrentHashMap<>();
        }
        activate();
    }

    @Override
    public void writeExternal(ObjectOutput out) throws IOException {
        lockInternal();
        try {
            doWriteObject(out);
        } finally {
            unlockInternal();
        }
    }


    @Override
    protected void doWriteObject(ObjectOutputStream stream) throws IOException {
        doWriteObject((ObjectOutput) stream);
    }

    @SuppressWarnings("deprecation")
    private void doWriteObject(ObjectOutput stream) throws IOException {
        // Write the scalar instance variables (except Manager)
        stream.writeObject(Long.valueOf(creationTime));
        stream.writeObject(Long.valueOf(lastAccessedTime));
        stream.writeObject(Integer.valueOf(maxInactiveInterval));
        stream.writeObject(Boolean.valueOf(isNew));
        stream.writeObject(Boolean.valueOf(isValid));
        stream.writeObject(Long.valueOf(thisAccessedTime));
        stream.writeObject(Long.valueOf(version));
        stream.writeBoolean(getPrincipal() instanceof Serializable);
        if (getPrincipal() instanceof Serializable) {
            // See StandardSession's notes on serializing Principal
            try {
                stream.writeObject(getPrincipal());
            } catch (NotSerializableException e) {
                manager.getContext().getLogger().warn(sm.getString("standardSession.principalNotSerializable", id), e);
            }
        }

        stream.writeObject(id);
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("deltaSession.writeSession", id));
        }

        if (manager instanceof ManagerBase && ((ManagerBase) manager).getPersistAuthenticationNotes()) {
            // Write the notes associated with authentication. Without these,
            // authentication can fail without sticky sessions or if there is a
            // fail-over during authentication.
            stream.writeObject(notes.get(org.apache.catalina.authenticator.Constants.SESSION_ID_NOTE));
            stream.writeObject(notes.get(org.apache.catalina.authenticator.Constants.FORM_REQUEST_NOTE));
        }

        // Accumulate the names of serializable and non-serializable attributes
        String[] keys = keys();
        List<String> saveNames = new ArrayList<>();
        List<Object> saveValues = new ArrayList<>();
        for (String key : keys) {
            Object value = attributes.get(key);
            if (value != null && !exclude(key, value) && isAttributeDistributable(key, value)) {
                saveNames.add(key);
                saveValues.add(value);
            }
        }

        // Serialize the attribute count and the Serializable attributes
        int n = saveNames.size();
        stream.writeObject(Integer.valueOf(n));
        for (int i = 0; i < n; i++) {
            stream.writeObject(saveNames.get(i));
            try {
                stream.writeObject(saveValues.get(i));
            } catch (NotSerializableException e) {
                log.error(sm.getString("standardSession.notSerializable", saveNames.get(i), id), e);
            }
        }

        // Serializable listeners
        ArrayList<SessionListener> saveListeners = new ArrayList<>();
        for (SessionListener listener : listeners) {
            if (listener instanceof ReplicatedSessionListener) {
                saveListeners.add(listener);
            }
        }
        stream.writeObject(Integer.valueOf(saveListeners.size()));
        for (SessionListener listener : saveListeners) {
            stream.writeObject(listener);
        }
    }


    // -------------------------------------------------------- Private Methods

    /**
     * Remove an attribute from this session without additional validation.
     *
     * @param name            Attribute name
     * @param notify          Whether to notify listeners
     * @param addDeltaRequest Whether to add a delta request entry
     */
    protected void removeAttributeInternal(String name, boolean notify, boolean addDeltaRequest) {
        // Remove this attribute from our collection. Listeners are called without the diff lock held.
        if (attributes.get(name) == null) {
            return;
        }

        super.removeAttributeInternal(name, notify);
        if (addDeltaRequest && !exclude(name, null)) {
            lockInternal();
            try {
                // Don't record a removal if the attribute has since been set again
                if (attributes.get(name) == null) {
                    deltaRequest.removeAttribute(name);
                }
            } finally {
                unlockInternal();
            }
        }
    }

    @Override
    public long getLastTimeReplicated() {
        return lastTimeReplicated;
    }

    @Override
    public long getVersion() {
        return version;
    }

    @Override
    public void setLastTimeReplicated(long lastTimeReplicated) {
        // Preserve the age of the supplied timestamp in the monotonic time used by the access replication checks
        this.lastTimeReplicatedNanos =
                System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis() - lastTimeReplicated);
        this.lastTimeReplicated = lastTimeReplicated;
    }

    @Override
    public long updateLastTimeReplicated() {
        // Read both clocks directly. Deriving the monotonic time from the epoch timestamp would require a second read
        // of the wall clock and a clock jump between the two reads would distort the recorded time.
        long nowNanos = System.nanoTime();
        long now = System.currentTimeMillis();
        this.lastTimeReplicatedNanos = nowNanos;
        this.lastTimeReplicated = now;
        return now;
    }

    /**
     * Returns the time the session was last replicated, measured with {@link System#nanoTime()}.
     *
     * @return the time of the last replication, as returned by {@link System#nanoTime()}
     */
    long getLastTimeReplicatedNanos() {
        return lastTimeReplicatedNanos;
    }

    @Override
    public void setVersion(long version) {
        this.version = version;
    }

    /**
     * Set the access count for this session.
     *
     * @param count Access count value
     */
    protected void setAccessCount(int count) {
        if (accessCount == null && ACTIVITY_CHECK) {
            accessCount = new AtomicInteger();
        }
        if (accessCount != null) {
            accessCount.set(count);
        }
    }
}
