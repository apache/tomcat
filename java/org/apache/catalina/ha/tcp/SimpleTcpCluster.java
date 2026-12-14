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
package org.apache.catalina.ha.tcp;

import java.beans.PropertyChangeSupport;
import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.management.ObjectName;

import org.apache.catalina.Container;
import org.apache.catalina.Context;
import org.apache.catalina.Engine;
import org.apache.catalina.Host;
import org.apache.catalina.Lifecycle;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.LifecycleState;
import org.apache.catalina.Manager;
import org.apache.catalina.Service;
import org.apache.catalina.Valve;
import org.apache.catalina.ha.CatalinaCluster;
import org.apache.catalina.ha.ClusterDeployer;
import org.apache.catalina.ha.ClusterListener;
import org.apache.catalina.ha.ClusterManager;
import org.apache.catalina.ha.ClusterMessage;
import org.apache.catalina.ha.ClusterValve;
import org.apache.catalina.ha.session.ClusterSessionListener;
import org.apache.catalina.ha.session.DeltaManager;
import org.apache.catalina.ha.session.JvmRouteBinderValve;
import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelListener;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.MembershipListener;
import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.catalina.tribes.group.interceptors.MessageDispatchInterceptor;
import org.apache.catalina.tribes.group.interceptors.TcpFailureDetector;
import org.apache.catalina.util.LifecycleMBeanBase;
import org.apache.catalina.util.ToStringUtil;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;

/**
 * A <b>Cluster </b> implementation using simple multicast. Responsible for setting up a cluster and provides callers
 * with a valid message receiver/sender.
 */
public class SimpleTcpCluster extends LifecycleMBeanBase
        implements CatalinaCluster, MembershipListener, ChannelListener {

    /**
     * Logger for this class.
     */
    public static final Log log = LogFactory.getLog(SimpleTcpCluster.class);

    // ----------------------------------------------------- Instance Variables

    /**
     * Lifecycle event fired before a member is registered.
     */
    public static final String BEFORE_MEMBERREGISTER_EVENT = "before_member_register";

    /**
     * Lifecycle event fired after a member is registered.
     */
    public static final String AFTER_MEMBERREGISTER_EVENT = "after_member_register";

    /**
     * Lifecycle event fired before a manager is registered.
     */
    public static final String BEFORE_MANAGERREGISTER_EVENT = "before_manager_register";

    /**
     * Lifecycle event fired after a manager is registered.
     */
    public static final String AFTER_MANAGERREGISTER_EVENT = "after_manager_register";

    /**
     * Lifecycle event fired before a manager is unregistered.
     */
    public static final String BEFORE_MANAGERUNREGISTER_EVENT = "before_manager_unregister";

    /**
     * Lifecycle event fired after a manager is unregistered.
     */
    public static final String AFTER_MANAGERUNREGISTER_EVENT = "after_manager_unregister";

    /**
     * Lifecycle event fired before a member is unregistered.
     */
    public static final String BEFORE_MEMBERUNREGISTER_EVENT = "before_member_unregister";

    /**
     * Lifecycle event fired after a member is unregistered.
     */
    public static final String AFTER_MEMBERUNREGISTER_EVENT = "after_member_unregister";

    /**
     * Lifecycle event fired when sending a message fails.
     */
    public static final String SEND_MESSAGE_FAILURE_EVENT = "send_message_failure";

    /**
     * Lifecycle event fired when receiving a message fails.
     */
    public static final String RECEIVE_MESSAGE_FAILURE_EVENT = "receive_message_failure";

    /**
     * Group channel.
     */
    protected Channel channel = new GroupChannel();


    /**
     * The string manager for this package.
     */
    protected static final StringManager sm = StringManager.getManager(Constants.Package);

    /**
     * The cluster name to join
     */
    protected String clusterName;

    /**
     * call Channel.heartbeat() at container background thread
     *
     * @see org.apache.catalina.tribes.group.GroupChannel#heartbeat()
     */
    protected boolean heartbeatBackgroundEnabled = false;

    /**
     * The Container associated with this Cluster.
     */
    protected Container container = null;

    /**
     * The property change support for this component.
     */
    protected final PropertyChangeSupport support = new PropertyChangeSupport(this);

    /**
     * The context name &lt;-&gt; manager association for distributed contexts.
     */
    protected final Map<String,ClusterManager> managers = new ConcurrentHashMap<>();

    /**
     * Template used to create new cluster managers for contexts.
     */
    protected ClusterManager managerTemplate = new DeltaManager();

    private final List<Valve> valves = new CopyOnWriteArrayList<>();

    private ClusterDeployer clusterDeployer;
    private ObjectName onameClusterDeployer;

    /**
     * Listeners of messages
     */
    protected final List<ClusterListener> clusterListeners = new CopyOnWriteArrayList<>();

    /**
     * Whether to notify the lifecycle listeners about message transfer failures.
     */
    private boolean notifyLifecycleListenerOnFailure = false;

    private int channelSendOptions = Channel.SEND_OPTIONS_ASYNCHRONOUS;

    private int channelStartOptions = Channel.DEFAULT;

    private final Map<Member,ObjectName> memberOnameMap = new ConcurrentHashMap<>();

    // ------------------------------------------------------------- Properties

    /**
     * Creates a new SimpleTcpCluster instance.
     */
    public SimpleTcpCluster() {
        // NO-OP
    }

    /**
     * Returns whether the heartbeat background thread is enabled.
     *
     * @return {@code true} if heartbeat is enabled in the background
     */
    public boolean isHeartbeatBackgroundEnabled() {
        return heartbeatBackgroundEnabled;
    }

    /**
     * Enables or disables the heartbeat background thread that calls heartbeat on the channel.
     *
     * @param heartbeatBackgroundEnabled {@code true} to enable background heartbeat
     */
    public void setHeartbeatBackgroundEnabled(boolean heartbeatBackgroundEnabled) {
        this.heartbeatBackgroundEnabled = heartbeatBackgroundEnabled;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void setClusterName(String clusterName) {
        this.clusterName = clusterName;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String getClusterName() {
        if (clusterName == null && container != null) {
            return container.getName();
        }
        return clusterName;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void setContainer(Container container) {
        Container oldContainer = this.container;
        this.container = container;
        support.firePropertyChange("container", oldContainer, this.container);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Container getContainer() {
        return this.container;
    }

    /**
     * Return whether the lifecycle listener should be notified on failure.
     *
     * @return {@code true} if the lifecycle listener should be notified on failure
     */
    public boolean isNotifyLifecycleListenerOnFailure() {
        return notifyLifecycleListenerOnFailure;
    }

    /**
     * Set whether the lifecycle listener should be notified on failure.
     *
     * @param notifyListenerOnFailure {@code true} to notify the lifecycle listener on failure
     */
    public void setNotifyLifecycleListenerOnFailure(boolean notifyListenerOnFailure) {
        boolean oldNotifyListenerOnFailure = this.notifyLifecycleListenerOnFailure;
        this.notifyLifecycleListenerOnFailure = notifyListenerOnFailure;
        support.firePropertyChange("notifyLifecycleListenerOnFailure", oldNotifyListenerOnFailure,
                this.notifyLifecycleListenerOnFailure);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void addValve(Valve valve) {
        if (valve instanceof ClusterValve && (!valves.contains(valve))) {
            valves.add(valve);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Valve[] getValves() {
        return valves.toArray(new Valve[0]);
    }

    /**
     * Get the cluster listeners associated with this cluster. If this Array has no listeners registered, a zero-length
     * array is returned.
     *
     * @return the listener array
     */
    public ClusterListener[] findClusterListeners() {
        return clusterListeners.toArray(new ClusterListener[0]);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void addClusterListener(ClusterListener listener) {
        if (listener != null && !clusterListeners.contains(listener)) {
            clusterListeners.add(listener);
            listener.setCluster(this);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void removeClusterListener(ClusterListener listener) {
        if (listener != null) {
            clusterListeners.remove(listener);
            listener.setCluster(null);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ClusterDeployer getClusterDeployer() {
        return clusterDeployer;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void setClusterDeployer(ClusterDeployer clusterDeployer) {
        this.clusterDeployer = clusterDeployer;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void setChannel(Channel channel) {
        this.channel = channel;
    }

    /**
     * Sets the manager template used to create new cluster managers.
     *
     * @param managerTemplate the manager template
     */
    public void setManagerTemplate(ClusterManager managerTemplate) {
        this.managerTemplate = managerTemplate;
    }

    /**
     * Sets the channel send options as an integer flag value.
     *
     * @param channelSendOptions the send options
     */
    public void setChannelSendOptions(int channelSendOptions) {
        this.channelSendOptions = channelSendOptions;
    }

    /**
     * Sets the channel send options as a comma-separated string of option names.
     *
     * @param channelSendOptions the send options as a string
     */
    public void setChannelSendOptions(String channelSendOptions) {

        int value = Channel.parseSendOptions(channelSendOptions);
        if (value > 0) {
            this.setChannelSendOptions(value);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean hasMembers() {
        return channel.hasMembers();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Member[] getMembers() {
        return channel.getMembers();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Member getLocalMember() {
        return channel.getLocalMember(true);
    }


    // --------------------------------------------------------- Public Methods

    /**
     * {@inheritDoc}
     */
    @Override
    public Map<String,ClusterManager> getManagers() {
        return managers;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Channel getChannel() {
        return channel;
    }

    /**
     * Returns the manager template used to create new cluster managers.
     *
     * @return the manager template
     */
    public ClusterManager getManagerTemplate() {
        return managerTemplate;
    }

    /**
     * Returns the channel send options as an integer flag value.
     *
     * @return the channel send options
     */
    public int getChannelSendOptions() {
        return channelSendOptions;
    }

    /**
     * returns the SendOptions as a comma separated list of names for use by JMX
     *
     * @return a comma separated list of the option names
     */
    public String getChannelSendOptionsName() {
        return Channel.getSendOptionsAsString(channelSendOptions);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public synchronized Manager createManager(String name) {
        if (log.isDebugEnabled()) {
            log.debug(sm.getString("simpleTcpCluster.createManager", name, getManagerTemplate().getClass().getName()));
        }
        ClusterManager manager = null;
        try {
            manager = managerTemplate.cloneFromTemplate();
            manager.setName(name);
        } catch (Exception e) {
            log.error(sm.getString("simpleTcpCluster.clustermanager.cloneFailed"), e);
            manager = new DeltaManager();
            // The name is required for replication message routing, a null
            // name would make the receiving nodes apply the messages to all
            // contexts
            manager.setName(name);
        } finally {
            if (manager != null) {
                manager.setCluster(this);
            }
        }
        return manager;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void registerManager(Manager manager) {

        if (!(manager instanceof ClusterManager)) {
            log.warn(sm.getString("simpleTcpCluster.clustermanager.notImplement", manager));
            return;
        }
        ClusterManager cmanager = (ClusterManager) manager;
        // Notify our interested LifecycleListeners
        fireLifecycleEvent(BEFORE_MANAGERREGISTER_EVENT, manager);
        String clusterName = getManagerName(cmanager.getName(), manager);
        cmanager.setName(clusterName);
        cmanager.setCluster(this);

        managers.put(clusterName, cmanager);
        // Notify our interested LifecycleListeners
        fireLifecycleEvent(AFTER_MANAGERREGISTER_EVENT, manager);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void removeManager(Manager manager) {
        if (manager instanceof ClusterManager) {
            ClusterManager cmgr = (ClusterManager) manager;
            // Notify our interested LifecycleListeners
            fireLifecycleEvent(BEFORE_MANAGERUNREGISTER_EVENT, manager);
            managers.remove(getManagerName(cmgr.getName(), manager));
            cmgr.setCluster(null);
            // Notify our interested LifecycleListeners
            fireLifecycleEvent(AFTER_MANAGERUNREGISTER_EVENT, manager);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String getManagerName(String name, Manager manager) {
        String clusterName = name;
        if (clusterName == null) {
            clusterName = manager.getContext().getName();
        }
        if (getContainer() instanceof Engine) {
            Context context = manager.getContext();
            Container host = context.getParent();
            if (host instanceof Host && clusterName != null && !(clusterName.startsWith(host.getName() + "#"))) {
                clusterName = host.getName() + "#" + clusterName;
            }
        }
        return clusterName;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Manager getManager(String name) {
        return managers.get(name);
    }

    // ------------------------------------------------------ Lifecycle Methods

    /**
     * {@inheritDoc}
     */
    @Override
    public void backgroundProcess() {
        if (clusterDeployer != null) {
            clusterDeployer.backgroundProcess();
        }

        // send a heartbeat through the channel
        if (isHeartbeatBackgroundEnabled() && channel != null) {
            channel.heartbeat();
        }

        // periodic event
        fireLifecycleEvent(PERIODIC_EVENT, null);
    }


    // ------------------------------------------------------ public

    /**
     * Initializes the cluster component and registers the cluster deployer with JMX.
     *
     * @throws LifecycleException if an initialization error occurs
     */
    @Override
    protected void initInternal() throws LifecycleException {
        super.initInternal();
        if (clusterDeployer != null) {
            StringBuilder name = new StringBuilder("type=Cluster");
            Container container = getContainer();
            if (container != null) {
                name.append(container.getMBeanKeyProperties());
            }
            name.append(",component=Deployer");
            onameClusterDeployer = register(clusterDeployer, name.toString());
        }
    }


    /**
     * Start Cluster and implement the requirements of {@link org.apache.catalina.util.LifecycleBase#startInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void startInternal() throws LifecycleException {

        if (log.isInfoEnabled()) {
            log.info(sm.getString("simpleTcpCluster.start"));
        }

        Service service = Container.getService(getContainer());
        if (service != null && service.getServer() != null) {
            channel.setUtilityExecutor(service.getServer().getUtilityExecutor());
        }

        try {
            checkDefaults();
            registerClusterValve();
            channel.addMembershipListener(this);
            channel.addChannelListener(this);
            channel.setName(getClusterName() + "-Channel");
            channel.start(channelStartOptions);
            if (clusterDeployer != null) {
                clusterDeployer.start();
            }
            registerMember(channel.getLocalMember(false));
        } catch (Exception e) {
            log.error(sm.getString("simpleTcpCluster.startUnable"), e);
            throw new LifecycleException(e);
        }

        setState(LifecycleState.STARTING);
    }

    /**
     * Sets default values for cluster listeners, valves, deployer, and channel
     * when they have not been configured explicitly.
     */
    protected void checkDefaults() {
        if (clusterListeners.isEmpty() && managerTemplate instanceof DeltaManager) {
            addClusterListener(new ClusterSessionListener());
        }
        if (valves.isEmpty()) {
            addValve(new JvmRouteBinderValve());
            addValve(new ReplicationValve());
        }
        if (clusterDeployer != null) {
            clusterDeployer.setCluster(this);
        }
        if (channel == null) {
            channel = new GroupChannel();
        }
        if (channel instanceof GroupChannel && !((GroupChannel) channel).getInterceptors().hasNext()) {
            channel.addInterceptor(new MessageDispatchInterceptor());
            channel.addInterceptor(new TcpFailureDetector());
        }
        if (heartbeatBackgroundEnabled) {
            channel.setHeartbeat(false);
        }
    }

    /**
     * Register all cluster valves with the pipeline of the host or engine.
     * <p>
     * If the cluster has been stopped and is being started again, the valves are the same instances that were removed
     * from the pipeline when the cluster was stopped (see {@link #unregisterClusterValve()}). If the container is
     * running, adding a valve to the pipeline also starts it. If the container is not running, which is the case if
     * the cluster is being started as part of starting the container, the pipeline starts the valves when the
     * container starts it.
     */
    protected void registerClusterValve() {
        if (container != null) {
            for (Valve v : valves) {
                ClusterValve valve = (ClusterValve) v;
                if (log.isTraceEnabled()) {
                    log.trace("Invoking addValve on " + getContainer() + " with class=" + valve.getClass().getName());
                }
                if (valve != null) {
                    // Set the cluster before adding the valve. If the container is running, adding the valve starts
                    // it and a valve that has been stopped with the cluster no longer has a reference to the cluster.
                    // The valve must have its cluster when it starts. If starting the valve fails, the pipeline
                    // destroys it.
                    valve.setCluster(this);
                    container.getPipeline().addValve(valve);
                }
            }
        }
    }

    /**
     * Unregister all cluster valves from the host or engine.
     * <p>
     * The valves are stopped and removed from the pipeline but they are not destroyed. A destroyed valve can't be
     * started again so destroying the valves would lose the configuration of any valve that was configured rather than
     * created by default and would leave anything that holds a reference to a valve (such as a cluster manager) with a
     * valve that can no longer be used. The cluster retains the valves so that, if it is started again,
     * {@link #registerClusterValve()} can add the same valves to the pipeline again. The cluster is responsible for
     * destroying the valves and does so when the cluster is destroyed (see {@link #destroyInternal()}).
     */
    protected void unregisterClusterValve() {
        if (container != null) {
            for (Valve v : valves) {
                ClusterValve valve = (ClusterValve) v;
                if (log.isTraceEnabled()) {
                    log.trace("Invoking removeValve on " + getContainer() + " with class=" + valve.getClass().getName());
                }
                if (valve != null) {
                    container.getPipeline().removeValve(valve, false);
                    valve.setCluster(null);
                }
            }
        }
    }


    /**
     * Stop Cluster and implement the requirements of {@link org.apache.catalina.util.LifecycleBase#stopInternal()}.
     *
     * @exception LifecycleException if this component detects a fatal error that prevents this component from being
     *                                   used
     */
    @Override
    protected void stopInternal() throws LifecycleException {

        setState(LifecycleState.STOPPING);
        LifecycleException stopException = null;

        if (clusterDeployer != null) {
            try {
                clusterDeployer.stop();
            } catch (Throwable t) {
                log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
                stopException = handleExceptionDuringStop(stopException, t);
            }
        }
        this.managers.clear();
        try {
            if (clusterDeployer != null) {
                clusterDeployer.setCluster(null);
            }
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
            stopException = handleExceptionDuringStop(stopException, t);
        }
        try {
            channel.stop(channelStartOptions);
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
            stopException = handleExceptionDuringStop(stopException, t);
        }
        // These steps must also run when stopping the channel failed,
        // otherwise the cluster valves remain in the container pipeline and
        // would be linked a second time on the next start
        try {
            channel.removeChannelListener(this);
            channel.removeMembershipListener(this);
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
            stopException = handleExceptionDuringStop(stopException, t);
        }
        try {
            unregisterClusterValve();
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
            stopException = handleExceptionDuringStop(stopException, t);
        }
        // Unregister the MBeans of the local member and of any remote members
        // for which memberDisappeared() did not fire during the stop
        for (ObjectName oname : memberOnameMap.values()) {
            try {
                unregister(oname);
            } catch (Throwable t) {
                ExceptionUtils.handleThrowable(t);
                log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
                stopException = handleExceptionDuringStop(stopException, t);
            }
        }
        memberOnameMap.clear();

        try {
            channel.setUtilityExecutor(null);
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            log.error(sm.getString("simpleTcpCluster.stopUnable"), t);
            stopException = handleExceptionDuringStop(stopException, t);
        }

        if (stopException != null) {
            throw stopException;
        }
    }


    private LifecycleException handleExceptionDuringStop(LifecycleException stopException, Throwable t) {
        if (stopException == null) {
            if (t instanceof LifecycleException) {
                return (LifecycleException) t;
            } else {
                return new LifecycleException(sm.getString("simpleTcpCluster.stopUnable"), t);
            }
        } else {
            stopException.addSuppressed(t);
            return stopException;
        }
    }


    /**
     * Destroys the cluster component and unregisters JMX MBeans.
     *
     * @throws LifecycleException if a destruction error occurs
     */
    @Override
    protected void destroyInternal() throws LifecycleException {
        if (onameClusterDeployer != null) {
            unregister(onameClusterDeployer);
            onameClusterDeployer = null;
        }
        // The valves were stopped and removed from the pipeline, but not destroyed, when the cluster was stopped so
        // that they could be used again if the cluster was started again. The cluster won't be started again so
        // destroy them now. A valve that has already been destroyed (for example, by the pipeline) is skipped.
        for (Valve v : valves) {
            if (v instanceof Lifecycle && ((Lifecycle) v).getState() != LifecycleState.DESTROYED) {
                try {
                    ((Lifecycle) v).destroy();
                } catch (LifecycleException e) {
                    log.error(sm.getString("simpleTcpCluster.valve.destroyFail", v.getClass().getName()), e);
                }
            }
        }
        super.destroyInternal();
    }


    @Override
    public String toString() {
        return ToStringUtil.toString(this);
    }


    /**
     * {@inheritDoc}
     */
    @Override
    public void send(ClusterMessage msg) {
        send(msg, null);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void send(ClusterMessage msg, Member dest) {
        send(msg, dest, this.channelSendOptions);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void send(ClusterMessage msg, Member dest, int sendOptions) {
        try {
            msg.setAddress(getLocalMember());
            if (dest != null) {
                if (!getLocalMember().equals(dest)) {
                    channel.send(new Member[] { dest }, msg, sendOptions);
                } else {
                    log.error(sm.getString("simpleTcpCluster.unableSend.localMember", msg));
                }
            } else {
                Member[] destmembers = channel.getMembers();
                if (destmembers.length > 0) {
                    channel.send(destmembers, msg, sendOptions);
                } else if (log.isDebugEnabled()) {
                    log.debug(sm.getString("simpleTcpCluster.noMembers", msg));
                }
            }
        } catch (Exception e) {
            log.error(sm.getString("simpleTcpCluster.sendFailed"), e);
            if (notifyLifecycleListenerOnFailure) {
                // Notify our interested LifecycleListeners
                fireLifecycleEvent(SEND_MESSAGE_FAILURE_EVENT, new SendMessageData(msg, dest, e));
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void memberAdded(Member member) {
        try {
            if (log.isInfoEnabled()) {
                log.info(sm.getString("simpleTcpCluster.member.added", member));
            }
            // Notify our interested LifecycleListeners
            fireLifecycleEvent(BEFORE_MEMBERREGISTER_EVENT, member);

            registerMember(member);

            // Notify our interested LifecycleListeners
            fireLifecycleEvent(AFTER_MEMBERREGISTER_EVENT, member);
        } catch (Exception e) {
            log.error(sm.getString("simpleTcpCluster.member.addFailed"), e);
        }

    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void memberDisappeared(Member member) {
        try {
            if (log.isInfoEnabled()) {
                log.info(sm.getString("simpleTcpCluster.member.disappeared", member));
            }
            // Notify our interested LifecycleListeners
            fireLifecycleEvent(BEFORE_MEMBERUNREGISTER_EVENT, member);

            unregisterMember(member);

            // Notify our interested LifecycleListeners
            fireLifecycleEvent(AFTER_MEMBERUNREGISTER_EVENT, member);
        } catch (Exception e) {
            log.error(sm.getString("simpleTcpCluster.member.removeFailed"), e);
        }
    }

    // --------------------------------------------------------- receiver
    // messages

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean accept(Serializable msg, Member sender) {
        return (msg instanceof ClusterMessage);
    }


    /**
     * {@inheritDoc}
     */
    @Override
    public void messageReceived(Serializable message, Member sender) {
        ClusterMessage fwd = (ClusterMessage) message;
        fwd.setAddress(sender);
        messageReceived(fwd);
    }

    /**
     * Processes a received cluster message by dispatching it to registered cluster listeners.
     *
     * @param message the cluster message that was received
     */
    public void messageReceived(ClusterMessage message) {

        if (log.isTraceEnabled() && message != null) {
            log.trace("Assuming clocks are synched: Replication for " + message.getUniqueId() + " took=" +
                    (System.currentTimeMillis() - (message).getTimestamp()) + " ms.");
        }

        // invoke all the listeners
        boolean accepted = false;
        if (message != null) {
            for (ClusterListener listener : clusterListeners) {
                if (listener.accept(message)) {
                    accepted = true;
                    listener.messageReceived(message);
                }
            }
            if (!accepted && notifyLifecycleListenerOnFailure) {
                Member dest = message.getAddress();
                // Notify our interested LifecycleListeners
                fireLifecycleEvent(RECEIVE_MESSAGE_FAILURE_EVENT, new SendMessageData(message, dest, null));
                if (log.isDebugEnabled()) {
                    log.debug(sm.getString("simpleTcpCluster.noListener", message, message.getClass().getName()));
                }
            }
        }
    }

    /**
     * Returns the channel start options.
     *
     * @return the channel start options
     */
    public int getChannelStartOptions() {
        return channelStartOptions;
    }

    /**
     * Sets the channel start options.
     *
     * @param channelStartOptions the channel start options
     */
    public void setChannelStartOptions(int channelStartOptions) {
        this.channelStartOptions = channelStartOptions;
    }


    // --------------------------------------------------------------------- JMX

    /**
     * Returns the JMX domain for this cluster, derived from the associated container.
     *
     * @return the JMX domain, or {@code null} if no container is set
     */
    @Override
    protected String getDomainInternal() {
        Container container = getContainer();
        if (container == null) {
            return null;
        }
        return container.getDomain();
    }

    /**
     * Returns the key properties used to build the JMX ObjectName for this cluster.
     *
     * @return the key properties string for JMX registration
     */
    @Override
    protected String getObjectNameKeyProperties() {
        StringBuilder name = new StringBuilder("type=Cluster");

        Container container = getContainer();
        if (container != null) {
            name.append(container.getMBeanKeyProperties());
        }

        return name.toString();
    }

    private void registerMember(Member member) {
        // JMX registration
        StringBuilder name = new StringBuilder("type=Cluster");
        Container container = getContainer();
        if (container != null) {
            name.append(container.getMBeanKeyProperties());
        }
        name.append(",component=Member,name=");
        name.append(ObjectName.quote(member.getName()));

        ObjectName oname = register(member, name.toString());
        memberOnameMap.put(member, oname);
    }

    private void unregisterMember(Member member) {
        if (member == null) {
            return;
        }
        ObjectName oname = memberOnameMap.remove(member);
        if (oname != null) {
            unregister(oname);
        }
    }
}
