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
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.LogManager;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import org.apache.catalina.tribes.group.GroupChannel;
import org.apache.tomcat.unittest.TesterLogValidationFilter;
import org.apache.tomcat.util.res.StringManager;

public class TestKubernetesMembershipProvider {

    /*
     * When the service account token cannot be read, the provider has no way to access the
     * Kubernetes API and never recovers, as the stream provider is only created at start. Such a
     * node stays out of the membership for its whole lifetime while the other nodes see its pod
     * and keep replicating to it, turning replication one way. The start must therefore fail
     * closed, like it does when the client certificate setup fails.
     */
    @Test
    public void testStartFailsWhenServiceAccountTokenUnreadable() throws Exception {
        // The provider reads the default token file when the environment does not redirect it, so
        // the test needs an environment without the file and without a redirect to another one
        Assume.assumeTrue(System.getenv(CloudMembershipProvider.CUSTOM_ENV_PREFIX + "SA_TOKEN_FILE") == null);
        Assume.assumeTrue(System.getenv("SA_TOKEN_FILE") == null);
        Assume.assumeTrue(
                System.getenv(CloudMembershipProvider.CUSTOM_ENV_PREFIX + "CLIENT_CERT_FILE") == null);
        Assume.assumeTrue(System.getenv("KUBERNETES_CLIENT_CERTIFICATE_FILE") == null);
        Assume.assumeFalse(Files.exists(
                FileSystems.getDefault().getPath("/var/run/secrets/kubernetes.io/serviceaccount/token")));

        ListenerCountingChannel channel = new ListenerCountingChannel();
        channel.setName("TestKubernetesMembershipProvider-" + System.nanoTime());

        CloudMembershipService service = new CloudMembershipService();
        service.setChannel(channel);
        service.setLocalMemberProperties("127.0.0.1", 4006, 0, 0);
        try {
            service.start(CloudMembershipService.MBR_RX);
            Assert.fail("start() must fail when the service account token cannot be read");
        } catch (IllegalStateException expected) {
            // The start fails closed rather than running without access to the API
            Assert.assertTrue(expected.getCause() instanceof IOException);
        }
        // A failed start must not leave the provider registered as a channel listener
        Assert.assertEquals(0, channel.getListenerCount());
    }


    /*
     * A non-positive expiration time expires every member on every heartbeat. Such a configuration must be
     * rejected when the provider is initialised, and must not leave an uninitialised provider behind.
     */
    @Test
    public void testStartRejectsNonPositiveExpirationTime() throws Exception {
        for (long expirationTime : new long[] { 0, -5 }) {
            GroupChannel channel = new GroupChannel();
            channel.setName("TestKubernetesMembershipProvider-" + System.nanoTime());

            CloudMembershipService service = new CloudMembershipService();
            service.setChannel(channel);
            service.setLocalMemberProperties("127.0.0.1", 4007, 0, 0);
            service.setExpirationTime(expirationTime);
            try {
                service.start(CloudMembershipService.MBR_RX);
                Assert.fail("start() must reject an expiration time of " + expirationTime);
            } catch (IllegalArgumentException expected) {
                // The configuration must be rejected before the provider is used
            }
            Assert.assertNull(service.getMembershipProvider());
        }
    }

    /*
     * The local member is resolved when the channel receiver starts, or is configured explicitly. Starting the
     * membership alone, without either, must fail with a clear error rather than a NumberFormatException from a
     * missing property, and must not leave a provider behind.
     */
    @Test
    public void testStartWithoutLocalMemberPropertiesFails() throws Exception {
        GroupChannel channel = new GroupChannel();
        channel.setName("TestKubernetesMembershipProvider-" + System.nanoTime());

        CloudMembershipService service = new CloudMembershipService();
        service.setChannel(channel);
        try {
            service.start(CloudMembershipService.MBR_RX);
            Assert.fail("start() must fail when the local member properties are not set");
        } catch (IllegalStateException expected) {
            // A clear configuration error rather than a NumberFormatException
        }
        Assert.assertNull(service.getMembershipProvider());
    }

    /*
     * Kubernetes mounts the namespace of the pod next to the service account token. Without a namespace in the
     * environment, the provider must use it rather than the default "tomcat" namespace, where it would usually not be
     * allowed to list pods and would never find the other members.
     */
    @Test
    public void testNamespaceReadFromServiceAccount() throws Exception {
        // Uses the environment of the test, which must not set a namespace
        Assume.assumeTrue(isEmpty(System.getenv(CloudMembershipProvider.CUSTOM_ENV_PREFIX + "NAMESPACE")));
        Assume.assumeTrue(isEmpty(System.getenv("KUBERNETES_NAMESPACE")));
        Path file = createNamespaceFile();
        try {
            KubernetesMembershipProvider provider = new KubernetesMembershipProvider();
            provider.serviceAccountNamespacePath = file;
            Assert.assertEquals("shop", provider.getNamespace());
        } finally {
            Files.delete(file);
        }
    }

    @Test
    public void testNamespaceFromFirstVariable() throws Exception {
        Assert.assertEquals("first", resolveNamespaceWithFile("first", "second"));
    }

    @Test
    public void testNamespaceFromSecondVariableWhenFirstNotSet() throws Exception {
        Assert.assertEquals("second", resolveNamespaceWithFile(null, "second"));
    }

    /*
     * A variable that is set to an empty value is treated as not set. It must not hide the variable that follows it.
     */
    @Test
    public void testNamespaceFromSecondVariableWhenFirstEmpty() throws Exception {
        Assert.assertEquals("second", resolveNamespaceWithFile("", "second"));
    }

    @Test
    public void testNamespaceFromServiceAccountWhenVariablesNotSet() throws Exception {
        Assert.assertEquals("shop", resolveNamespaceWithFile(null, null));
    }

    @Test
    public void testNamespaceFromServiceAccountWhenVariablesEmpty() throws Exception {
        Assert.assertEquals("shop", resolveNamespaceWithFile("", ""));
    }

    /*
     * Resolves the namespace for the given values of the environment variables, in a pod with the namespace "shop".
     */
    private static String resolveNamespaceWithFile(String... configuredNamespaces) throws IOException {
        Path file = createNamespaceFile();
        try {
            KubernetesMembershipProvider provider = new KubernetesMembershipProvider();
            provider.serviceAccountNamespacePath = file;
            return provider.resolveNamespace(configuredNamespaces);
        } finally {
            Files.delete(file);
        }
    }

    private static Path createNamespaceFile() throws IOException {
        Path file = Files.createTempFile("namespace", null);
        // Kubernetes writes the namespace without a line ending, but tolerate one
        Files.write(file, "shop\n".getBytes(StandardCharsets.US_ASCII));
        return file;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    /*
     * Outside Kubernetes there is no namespace file. That is not a failure to read it, so it must not be logged as one.
     */
    @Test
    public void testDefaultNamespaceWithoutServiceAccountNamespace() throws Exception {
        doTestDefaultNamespace(FileSystems.getDefault().getPath("does-not-exist-" + System.nanoTime(), "namespace"), 0);
    }

    @Test
    public void testDefaultNamespaceWithEmptyServiceAccountNamespace() throws Exception {
        Path file = Files.createTempFile("namespace", null);
        try {
            doTestDefaultNamespace(file, 0);
        } finally {
            Files.delete(file);
        }
    }

    /*
     * A directory is readable but it cannot be read as a file, so the read fails.
     */
    @Test
    public void testDefaultNamespaceWithUnreadableServiceAccountNamespace() throws Exception {
        Path directory = Files.createTempDirectory("namespace");
        try {
            doTestDefaultNamespace(directory, 1);
        } finally {
            Files.delete(directory);
        }
    }

    private void doTestDefaultNamespace(Path namespacePath, int expectedReadFailures) {
        KubernetesMembershipProvider provider = new KubernetesMembershipProvider();
        provider.serviceAccountNamespacePath = namespacePath;

        String loggerName = KubernetesMembershipProvider.class.getName();
        String readFailed = StringManager.getManager(KubernetesMembershipProvider.class)
                .getString("kubernetesMembershipProvider.serviceAccountNamespaceReadFailed", namespacePath);
        TesterLogValidationFilter filter = TesterLogValidationFilter.add(Level.WARNING, readFailed, null, loggerName);
        try {
            Assert.assertEquals("tomcat", provider.resolveNamespace("", ""));
            Assert.assertEquals(expectedReadFailures, filter.getMessageCount());
        } finally {
            LogManager.getLogManager().getLogger(loggerName).setFilter(null);
        }
    }

    private static class ListenerCountingChannel extends GroupChannel {
        int getListenerCount() {
            return channelListeners.size();
        }
    }
}
