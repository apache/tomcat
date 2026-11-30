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
package org.apache.catalina.tribes.group;

import org.apache.catalina.tribes.Channel;
import org.apache.catalina.tribes.ChannelException;
import org.apache.catalina.tribes.ChannelMessage;
import org.apache.catalina.tribes.ChannelReceiver;
import org.apache.catalina.tribes.ChannelSender;
import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.MembershipService;
import org.apache.catalina.tribes.MessageListener;
import org.apache.catalina.tribes.UniqueId;
import org.apache.catalina.tribes.membership.McastService;
import org.apache.catalina.tribes.membership.StaticMember;
import org.apache.catalina.tribes.transport.ReplicationTransmitter;
import org.apache.catalina.tribes.transport.SenderState;
import org.apache.catalina.tribes.transport.nio.NioReceiver;
import org.apache.catalina.tribes.util.Arrays;
import org.apache.catalina.tribes.util.Logs;
import org.apache.catalina.tribes.util.StringManager;

/**
 * The channel coordinator object coordinates the membership service, the sender and the receiver. This is the last
 * interceptor in the chain.
 */
public class ChannelCoordinator extends ChannelInterceptorBase implements MessageListener {
    /**
     * String manager for this class.
     */
    protected static final StringManager sm = StringManager.getManager(ChannelCoordinator.class);

    /**
     * The cluster receiver.
     */
    private ChannelReceiver clusterReceiver;

    /**
     * The cluster sender.
     */
    private ChannelSender clusterSender;

    /**
     * The membership service.
     */
    private MembershipService membershipService;

    /**
     * Current start level.
     */
    private int startLevel = 0;

    /**
     * Default constructor.
     */
    public ChannelCoordinator() {
        this(new NioReceiver(), new ReplicationTransmitter(), new McastService());
    }

    /**
     * Construct a ChannelCoordinator with the specified receiver, sender and membership service.
     *
     * @param receiver The channel receiver
     * @param sender The channel sender
     * @param service The membership service
     */
    public ChannelCoordinator(ChannelReceiver receiver, ChannelSender sender, MembershipService service) {

        // These option flags do not affect the send path of this coordinator (it never calls okToProcess). They are
        // only visible to GroupChannel.checkOptionFlags() when optionCheck is enabled.
        this.optionFlag = Channel.SEND_OPTIONS_BYTE_MESSAGE | Channel.SEND_OPTIONS_USE_ACK |
                Channel.SEND_OPTIONS_SYNCHRONIZED_ACK;

        this.setClusterReceiver(receiver);
        this.setClusterSender(sender);
        this.setMembershipService(service);
    }

    /**
     * Send a message to one or more members in the cluster
     *
     * @param destination Member[] - the destinations, null or zero length means all
     * @param msg         ClusterMessage - the message to send
     * @param payload     InterceptorPayload - optional payload carrying error handlers and metadata
     */
    @Override
    public void sendMessage(Member[] destination, ChannelMessage msg, InterceptorPayload payload)
            throws ChannelException {
        if (destination == null) {
            destination = membershipService.getMembers();
        }
        if ((msg.getOptions() & Channel.SEND_OPTIONS_MULTICAST) == Channel.SEND_OPTIONS_MULTICAST) {
            membershipService.broadcast(msg);
        } else {
            clusterSender.sendMessage(msg, destination);
        }
        if (Logs.MESSAGES.isTraceEnabled()) {
            Logs.MESSAGES.trace("ChannelCoordinator - Sent msg:" + new UniqueId(msg.getUniqueId()) + " at " +
                    new java.sql.Timestamp(System.currentTimeMillis()) + " to " + Arrays.toNameString(destination));
        }
    }


    @Override
    public void start(int svc) throws ChannelException {
        this.internalStart(svc);
    }

    @Override
    public void stop(int svc) throws ChannelException {
        this.internalStop(svc);
    }

    /**
     * Returns the bit mask of the services that are currently started.
     *
     * @return the started service flags
     */
    synchronized int getStartLevel() {
        return startLevel;
    }


    /**
     * Starts up the channel. This can be called multiple times for individual services to start The svc parameter can
     * be the logical or value of any constants
     *
     * @param svc int value of <BR>
     *                DEFAULT - will start all services <BR>
     *                MBR_RX_SEQ - starts the membership receiver <BR>
     *                MBR_TX_SEQ - starts the membership broadcaster <BR>
     *                SND_TX_SEQ - starts the replication transmitter<BR>
     *                SND_RX_SEQ - starts the replication receiver<BR>
     *
     * @throws ChannelException if a startup error occurs or the service is already started.
     */
    protected synchronized void internalStart(int svc) throws ChannelException {
        try {
            boolean valid = false;
            // make sure we don't pass down any flags that are unrelated to the bottom layer
            svc = svc & Channel.DEFAULT;

            if (startLevel == Channel.DEFAULT) {
                return; // we have already started up all components
            }
            if (svc == 0) {
                return;// nothing to start
            }

            // only start the services that are not started yet, so that a request
            // that partially overlaps with the started services does not start the
            // already started ones a second time
            int toStart = svc & ~startLevel;
            if (toStart == 0) {
                throw new ChannelException(sm.getString("channelCoordinator.alreadyStarted", Integer.toString(svc)));
            }

            // must start the receiver first so that we can coordinate the port it
            // listens to with the local membership settings
            if (Channel.SND_RX_SEQ == (toStart & Channel.SND_RX_SEQ)) {
                clusterReceiver.setMessageListener(this);
                clusterReceiver.setChannel(getChannel());
                clusterReceiver.start();
                startLevel = startLevel | Channel.SND_RX_SEQ;
                // synchronize, big time FIXME
                Member localMember = getChannel().getLocalMember(false);
                if (localMember instanceof StaticMember) {
                    // static member
                    StaticMember staticMember = (StaticMember) localMember;
                    staticMember.setHost(getClusterReceiver().getHost());
                    staticMember.setPort(getClusterReceiver().getBoundPort());
                    staticMember.setSecurePort(getClusterReceiver().getBoundSecurePort());
                } else {
                    // multicast member
                    membershipService.setLocalMemberProperties(getClusterReceiver().getHost(),
                            getClusterReceiver().getBoundPort(), getClusterReceiver().getBoundSecurePort(),
                            getClusterReceiver().getBoundUdpPort());
                }
                valid = true;
            }
            if (Channel.SND_TX_SEQ == (toStart & Channel.SND_TX_SEQ)) {
                clusterSender.setChannel(getChannel());
                clusterSender.start();
                startLevel = startLevel | Channel.SND_TX_SEQ;
                valid = true;
            }

            if (Channel.MBR_RX_SEQ == (toStart & Channel.MBR_RX_SEQ)) {
                membershipService.setMembershipListener(this);
                membershipService.setChannel(getChannel());
                if (membershipService instanceof McastService) {
                    /*
                     * Data broadcasts received over multicast are unauthenticated clear text datagrams. A secure
                     * channel cannot send them (see GroupChannel.send()) so do not accept them either. Without a
                     * listener the membership service only processes membership pings. The listener is explicitly
                     * cleared as it may have been set when the membership service was configured.
                     */
                    boolean secure = getChannel() instanceof GroupChannel && ((GroupChannel) getChannel()).getSecure();
                    ((McastService) membershipService).setMessageListener(secure ? null : this);
                }
                membershipService.start(MembershipService.MBR_RX);
                startLevel = startLevel | Channel.MBR_RX_SEQ;
                valid = true;
            }
            if (Channel.MBR_TX_SEQ == (toStart & Channel.MBR_TX_SEQ)) {
                membershipService.setChannel(getChannel());
                membershipService.start(MembershipService.MBR_TX);
                startLevel = startLevel | Channel.MBR_TX_SEQ;
                valid = true;
            }

            if (!valid) {
                throw new IllegalArgumentException(sm.getString("channelCoordinator.invalid.startLevel"));
            }
        } catch (ChannelException cx) {
            throw cx;
        } catch (Exception e) {
            throw new ChannelException(e);
        }
    }

    /**
     * Shuts down the channel. This can be called multiple times for individual services to shutdown The svc parameter
     * can be the logical or value of any constants
     *
     * @param svc int value of <BR>
     *                DEFAULT - will shutdown all services <BR>
     *                MBR_RX_SEQ - stops the membership receiver <BR>
     *                MBR_TX_SEQ - stops the membership broadcaster <BR>
     *                SND_TX_SEQ - stops the replication transmitter<BR>
     *                SND_RX_SEQ - stops the replication receiver<BR>
     *
     * @throws ChannelException if a shutdown error occurs or the service is already stopped.
     */
    protected synchronized void internalStop(int svc) throws ChannelException {
        try {
            // make sure we don't pass down any flags that are unrelated to the bottom layer
            svc = svc & Channel.DEFAULT;

            if (startLevel == 0) {
                return; // we have already stopped up all components
            }
            if (svc == 0) {
                return;// nothing to stop
            }

            boolean valid = false;
            if (Channel.MBR_TX_SEQ == (svc & Channel.MBR_TX_SEQ)) {
                membershipService.stop(MembershipService.MBR_TX);
                valid = true;
            }
            if (Channel.MBR_RX_SEQ == (svc & Channel.MBR_RX_SEQ)) {
                membershipService.stop(MembershipService.MBR_RX);
                if (membershipService instanceof McastService) {
                    ((McastService) membershipService).setMessageListener(null);
                }
                membershipService.setMembershipListener(null);
                valid = true;

            }
            if (Channel.SND_TX_SEQ == (svc & Channel.SND_TX_SEQ)) {
                clusterSender.stop();
                valid = true;
            }
            if (Channel.SND_RX_SEQ == (svc & Channel.SND_RX_SEQ)) {
                clusterReceiver.stop();
                clusterReceiver.setMessageListener(null);
                valid = true;
            }
            if (!valid) {
                throw new IllegalArgumentException(sm.getString("channelCoordinator.invalid.startLevel"));
            }

            startLevel = (startLevel & (~svc));
            if (startLevel == 0) {
                setChannel(null);
            }
        } catch (Exception e) {
            throw new ChannelException(e);
        }
    }

    @Override
    public void memberAdded(Member member) {
        SenderState.getSenderState(member);
        super.memberAdded(member);
    }

    @Override
    public void memberDisappeared(Member member) {
        SenderState.removeSenderState(member);
        super.memberDisappeared(member);
    }

    @Override
    public void messageReceived(ChannelMessage msg) {
        if (Logs.MESSAGES.isTraceEnabled()) {
            Logs.MESSAGES.trace("ChannelCoordinator - Received msg:" + new UniqueId(msg.getUniqueId()) + " at " +
                    new java.sql.Timestamp(System.currentTimeMillis()) + " from " + msg.getAddress().getName());
        }
        super.messageReceived(msg);
    }

    @Override
    public boolean accept(ChannelMessage msg) {
        return true;
    }

    /**
     * Returns the cluster receiver.
     *
     * @return the cluster receiver
     */
    public synchronized ChannelReceiver getClusterReceiver() {
        return clusterReceiver;
    }

    /**
     * Returns the cluster sender.
     *
     * @return the cluster sender
     */
    public ChannelSender getClusterSender() {
        return clusterSender;
    }

    /**
     * Returns the membership service.
     *
     * @return the membership service
     */
    public synchronized MembershipService getMembershipService() {
        return membershipService;
    }

    /**
     * Sets the cluster receiver.
     *
     * @param clusterReceiver The new cluster receiver
     */
    public synchronized void setClusterReceiver(ChannelReceiver clusterReceiver) {
        if (startLevel != 0) {
            throw new IllegalStateException(sm.getString("channelCoordinator.invalidState.notStopped"));
        }
        if (this.clusterReceiver == clusterReceiver) {
            return;
        }
        if (this.clusterReceiver != null) {
            this.clusterReceiver.setMessageListener(null);
        }
        this.clusterReceiver = clusterReceiver;
        if (this.clusterReceiver != null) {
            this.clusterReceiver.setMessageListener(this);
        }
    }

    /**
     * Sets the cluster sender.
     *
     * @param clusterSender The new cluster sender
     */
    public synchronized void setClusterSender(ChannelSender clusterSender) {
        if (startLevel != 0) {
            throw new IllegalStateException(sm.getString("channelCoordinator.invalidState.notStopped"));
        }
        this.clusterSender = clusterSender;
    }

    /**
     * Sets the membership service.
     *
     * @param membershipService The new membership service
     */
    public synchronized void setMembershipService(MembershipService membershipService) {
        if (startLevel != 0) {
            throw new IllegalStateException(sm.getString("channelCoordinator.invalidState.notStopped"));
        }
        if (this.membershipService == membershipService) {
            return;
        }
        if (this.membershipService != null) {
            this.membershipService.setMembershipListener(null);
            if (this.membershipService instanceof McastService) {
                ((McastService) this.membershipService).setMessageListener(null);
            }
        }
        this.membershipService = membershipService;
        if (this.membershipService != null) {
            this.membershipService.setMembershipListener(this);
            if (this.membershipService instanceof McastService) {
                ((McastService) this.membershipService).setMessageListener(this);
            }
        }
    }

    @Override
    public void heartbeat() {
        ChannelSender clusterSender = this.clusterSender;
        if (clusterSender != null) {
            clusterSender.heartbeat();
        }
        super.heartbeat();
    }

    @Override
    public boolean hasMembers() {
        return this.getMembershipService().hasMembers();
    }

    @Override
    public Member[] getMembers() {
        return this.getMembershipService().getMembers();
    }

    @Override
    public Member getMember(Member mbr) {
        return this.getMembershipService().getMember(mbr);
    }


    @Override
    public Member getLocalMember(boolean incAlive) {
        return this.getMembershipService().getLocalMember(incAlive);
    }


}
