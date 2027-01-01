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
package org.apache.catalina.tribes.membership.cloud;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.apache.catalina.tribes.Member;
import org.apache.catalina.tribes.MembershipService;
import org.apache.catalina.tribes.membership.MemberImpl;
import org.apache.juli.logging.Log;
import org.apache.juli.logging.LogFactory;
import org.apache.tomcat.util.json.JSONParser;

/**
 * A {@link org.apache.catalina.tribes.MembershipProvider} that uses Kubernetes API to retrieve the members of a
 * cluster.<br>
 */
public class KubernetesMembershipProvider extends CloudMembershipProvider {

    /**
     * Default constructor.
     */
    public KubernetesMembershipProvider() {
    }

    private static final String IPV6_URL = "%s://[%s]:%s/api/%s/namespaces/%s/pods";
    private static final String URL = "%s://%s:%s/api/%s/namespaces/%s/pods";

    private static final Log log = LogFactory.getLog(KubernetesMembershipProvider.class);

    private static final String SERVICE_ACCOUNT_DIR = "/var/run/secrets/kubernetes.io/serviceaccount/";

    private Path saTokenPath;
    private FileTime saTokenLastModifiedTime;

    /*
     * The file that holds the namespace of the pod. Kubernetes mounts it with the service account credentials, unless
     * the pod has opted out of that mount. Package private so that tests can point it at another file.
     */
    Path serviceAccountNamespacePath = FileSystems.getDefault().getPath(SERVICE_ACCOUNT_DIR + "namespace");


    @Override
    public void start(int level) throws Exception {
        if ((level & MembershipService.MBR_RX) == 0) {
            return;
        }

        // Set up Kubernetes API parameters
        String namespace = getNamespace();

        if (log.isDebugEnabled()) {
            log.debug(sm.getString("cloudMembershipProvider.start", namespace));
        }

        String protocol = getEnv(CUSTOM_ENV_PREFIX + "MASTER_PROTOCOL", "KUBERNETES_MASTER_PROTOCOL");
        if (protocol == null) {
            protocol = "https";
        }
        String masterHost = getEnv(CUSTOM_ENV_PREFIX + "MASTER_HOST", "KUBERNETES_SERVICE_HOST");
        String masterPort = getEnv(CUSTOM_ENV_PREFIX + "MASTER_PORT", "KUBERNETES_SERVICE_PORT");

        String clientCertificateFile =
                getEnv(CUSTOM_ENV_PREFIX + "CLIENT_CERT_FILE", "KUBERNETES_CLIENT_CERTIFICATE_FILE");
        String caCertFile = getEnv(CUSTOM_ENV_PREFIX + "CA_CERT_FILE", "KUBERNETES_CA_CERTIFICATE_FILE");
        if (caCertFile == null) {
            caCertFile = SERVICE_ACCOUNT_DIR + "ca.crt";
        }

        if (clientCertificateFile == null) {
            String saTokenFile = getEnv(CUSTOM_ENV_PREFIX + "SA_TOKEN_FILE", "SA_TOKEN_FILE");
            if (saTokenFile == null) {
                saTokenFile = SERVICE_ACCOUNT_DIR + "token";
            }
            try {
                saTokenPath = FileSystems.getDefault().getPath(saTokenFile);
                byte[] bytes = Files.readAllBytes(saTokenPath);
                streamProvider = new TokenStreamProvider(new String(bytes, StandardCharsets.US_ASCII), caCertFile);
                saTokenLastModifiedTime = Files.getLastModifiedTime(saTokenPath);
            } catch (IOException ioe) {
                // Without the token, the Kubernetes API cannot be accessed and a provider without a
                // stream provider never recovers, keeping this node out of the membership for its
                // whole lifetime while the other nodes keep replicating to it. Fail the start
                // instead, as the client certificate branch does for its own errors.
                throw new IllegalStateException(sm.getString(
                        "kubernetesMembershipProvider.serviceAccountTokenReadFailed", saTokenFile), ioe);
            }
        } else {
            String clientKeyFile = getEnv("KUBERNETES_CLIENT_KEY_FILE");
            if (clientKeyFile == null) {
                // Without the key, the Kubernetes API cannot be accessed and a provider without a stream provider
                // never recovers. Fail the start, as is done when the service account token cannot be read.
                throw new IllegalStateException(sm.getString("kubernetesMembershipProvider.noKey"));
            }
            String clientKeyPassword = getEnv("KUBERNETES_CLIENT_KEY_PASSWORD");
            String clientKeyAlgo = getEnv("KUBERNETES_CLIENT_KEY_ALGO");
            if (clientKeyAlgo == null) {
                clientKeyAlgo = "RSA";
            }
            streamProvider = new CertificateStreamProvider(clientCertificateFile, clientKeyFile, clientKeyPassword,
                    clientKeyAlgo, caCertFile);
        }

        String ver = getEnv(CUSTOM_ENV_PREFIX + "API_VERSION", "KUBERNETES_API_VERSION");
        if (ver == null) {
            ver = "v1";
        }

        String labels = getEnv(CUSTOM_ENV_PREFIX + "LABELS", "KUBERNETES_LABELS");

        namespace = URLEncoder.encode(namespace, StandardCharsets.UTF_8);
        labels = labels == null ? null : URLEncoder.encode(labels, StandardCharsets.UTF_8);

        String urlFormat = URL;
        if (masterHost != null && masterHost.indexOf(':') != -1) {
            // [] must be used around raw IPv6
            urlFormat = IPV6_URL;
        }
        url = String.format(urlFormat, protocol, masterHost, masterPort, ver, namespace);
        if (labels != null && !labels.isEmpty()) {
            url = url + "?labelSelector=" + labels;
        }

        // Everything that can reject the configuration is done. Only now create the membership and register as a
        // channel listener so that a failed start does not leave the listener registered.
        super.start(level);

        // Fetch initial members
        heartbeat();
    }


    /**
     * {@inheritDoc}
     * <p>
     * The namespace of the pod is read from the service account namespace file, if Kubernetes has mounted it in the
     * pod. A pod can opt out of that mount.
     */
    @Override
    protected String getDefaultNamespace() {
        if (!Files.isReadable(serviceAccountNamespacePath)) {
            return null;
        }
        try {
            String namespace =
                    new String(Files.readAllBytes(serviceAccountNamespacePath), StandardCharsets.US_ASCII).trim();
            if (log.isDebugEnabled()) {
                log.debug(sm.getString("kubernetesMembershipProvider.namespaceFromServiceAccount", namespace,
                        serviceAccountNamespacePath));
            }
            return namespace;
        } catch (IOException ioe) {
            log.warn(sm.getString("kubernetesMembershipProvider.serviceAccountNamespaceReadFailed",
                    serviceAccountNamespacePath), ioe);
            return null;
        }
    }


    @Override
    public boolean stop(int level) throws Exception {
        try {
            return super.stop(level);
        } finally {
            streamProvider = null;
        }
    }


    @Override
    protected Member[] fetchMembers() {
        if (streamProvider == null) {
            return null;
        }

        reloadSaTokenIfChanged();

        List<MemberImpl> members = new ArrayList<>();

        try (InputStream stream = streamProvider.openStream(url, headers, connectionTimeout, readTimeout);
                InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            if (!parsePods(reader, members)) {
                return null;
            }
        } catch (IOException ioe) {
            log.error(sm.getString("kubernetesMembershipProvider.streamError"), ioe);
            return null;
        }

        return members.toArray(new Member[0]);
    }


    private void reloadSaTokenIfChanged() {
        if (saTokenPath == null) {
            // Service account token not being used.
            return;
        }
        if (!Files.exists(saTokenPath)) {
            // If the service account token is being used, this path should exist
            log.warn(sm.getString("kubernetesMembershipProvider.serviceAccountTokenMissing", saTokenPath));
            return;
        }
        try {
            FileTime oldSaTokenLastModifiedTime = saTokenLastModifiedTime;
            saTokenLastModifiedTime = Files.getLastModifiedTime(saTokenPath);
            // Use != to protect against clock issues
            if (!saTokenLastModifiedTime.equals(oldSaTokenLastModifiedTime)) {
                byte[] bytes = Files.readAllBytes(saTokenPath);
                ((TokenStreamProvider) streamProvider).setToken(new String(bytes, StandardCharsets.US_ASCII));
            }
        } catch (IOException ioe) {
            log.error(sm.getString("kubernetesMembershipProvider.streamError"), ioe);
        }
    }


    /*
     * A node must recognise its own pod, or it adds itself to the membership as another member. The Kubernetes API
     * reports the pod's address, which may not match localIp as text: IPv6 addresses come compressed
     * (fd00:10:244:1::5) while localIp, from InetAddress.getLocalHost(), does not (fd00:10:244:1:0:0:0:5); and on a
     * dual-stack pod localIp is only one of the pod's addresses, so the API may report the other family. Compare the
     * parsed address with localIp and, failing that, with every address bound to this node, rather than its text.
     * Parsing an address literal does not use DNS. Package private for tests.
     */
    boolean isLocalAddress(String ip) {
        if (ip.equals(localIp)) {
            return true;
        }
        InetAddress address;
        try {
            address = InetAddress.getByName(ip);
        } catch (UnknownHostException e) {
            return false;
        }
        if (localIp != null) {
            try {
                if (address.equals(InetAddress.getByName(localIp))) {
                    return true;
                }
            } catch (UnknownHostException e) {
                // Not a match through localIp; fall back to this node's bound addresses
            }
        }
        // localIp is a single address, so it misses the other address of a dual-stack pod. The pod's address is
        // bound to one of this node's interfaces whatever its family, so recognise it there.
        try {
            return NetworkInterface.getByInetAddress(address) != null;
        } catch (SocketException e) {
            return false;
        }
    }


    /**
     * Parses the pod data from the given reader and populates the members list.
     *
     * @param reader The reader with pod data
     * @param members The list to populate with members
     * @return {@code true} if no error occurred
     */
    @SuppressWarnings("unchecked")
    protected boolean parsePods(Reader reader, List<MemberImpl> members) {
        JSONParser parser = new JSONParser(reader);
        try {
            LinkedHashMap<String,Object> json = parser.object();
            Object itemsObject = json.get("items");
            if (!(itemsObject instanceof List<?>)) {
                log.error(sm.getString("kubernetesMembershipProvider.invalidPodsList", "no items"));
                return false;
            }
            List<Object> items = (List<Object>) itemsObject;
            for (Object podObject : items) {
                if (!(podObject instanceof LinkedHashMap<?,?>)) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "item"));
                    continue;
                }
                LinkedHashMap<String,Object> pod = (LinkedHashMap<String,Object>) podObject;
                // If there is a "kind", check it is "Pod"
                Object podKindObject = pod.get("kind");
                if (podKindObject != null && !"Pod".equals(podKindObject)) {
                    continue;
                }
                // "metadata" contains "name", "uid" and "creationTimestamp"
                Object metadataObject = pod.get("metadata");
                if (!(metadataObject instanceof LinkedHashMap<?,?>)) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "metadata"));
                    continue;
                }
                LinkedHashMap<String,Object> metadata = (LinkedHashMap<String,Object>) metadataObject;
                Object nameObject = metadata.get("name");
                if (nameObject == null) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "name"));
                    continue;
                }
                Object objectUid = metadata.get("uid");
                Object creationTimestampObject = metadata.get("creationTimestamp");
                if (creationTimestampObject == null) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "creationTimestamp"));
                    continue;
                }
                // "status" contains "phase" (which must be "Running") and "podIP"
                Object statusObject = pod.get("status");
                if (!(statusObject instanceof LinkedHashMap<?,?>)) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "status"));
                    continue;
                }
                LinkedHashMap<String,Object> status = (LinkedHashMap<String,Object>) statusObject;
                if (!"Running".equals(status.get("phase"))) {
                    continue;
                }
                Object podIPObject = status.get("podIP");
                if (podIPObject == null) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "podIP"));
                    continue;
                }
                String podIP = podIPObject.toString();
                String uid = (objectUid == null) ? podIP : objectUid.toString();

                // We found ourselves, ignore
                if (isLocalAddress(podIP)) {
                    // Update the UID on initial lookup
                    Member localMember = service.getLocalMember(false);
                    if (localMember != null && localMember.getUniqueId() == CloudMembershipService.INITIAL_ID &&
                            localMember instanceof MemberImpl) {
                        byte[] id = digest(uid.getBytes(StandardCharsets.US_ASCII));
                        ((MemberImpl) localMember).setUniqueId(id);
                    }
                    continue;
                }

                long aliveTime;
                try {
                    aliveTime = Duration.between(Instant.parse(creationTimestampObject.toString()), startTime).toMillis();
                } catch (DateTimeParseException e) {
                    log.warn(sm.getString("kubernetesMembershipProvider.invalidPod", "creationTimestamp"), e);
                    continue;
                }

                MemberImpl member;
                try {
                    member = new MemberImpl(podIP, port, aliveTime);
                } catch (IOException ioe) {
                    // Shouldn't happen:
                    // an exception is thrown if hostname can't be resolved to IP, but we already provide an IP
                    log.error(sm.getString("kubernetesMembershipProvider.memberError"), ioe);
                    continue;
                }
                byte[] id = digest(uid.getBytes(StandardCharsets.US_ASCII));
                member.setUniqueId(id);
                members.add(member);
            }
        } catch (Exception e) {
            log.error(sm.getString("kubernetesMembershipProvider.jsonError"), e);
            return false;
        }
        return true;
    }
}
