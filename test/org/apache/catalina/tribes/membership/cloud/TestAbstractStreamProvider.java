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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.Assert;
import org.junit.Test;

/*
 * A CA bundle can hold several CA certificates with the same subject, for example the old and the new CA while the
 * Kubernetes CA is being rotated. All of them must be trusted.
 */
public class TestAbstractStreamProvider {

    // Two different self-signed CA certificates, both with the subject CN=kubernetes
    private static final String SAME_SUBJECT_BUNDLE =
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBgDCCASegAwIBAgIUYo1pj+GW8ql/b6cmTtK2ZlQbXQUwCgYIKoZIzj0EAwIw\n" +
            "FTETMBEGA1UEAwwKa3ViZXJuZXRlczAgFw0yNjEyMjUwODEyNDRaGA8yMTI2MTIw\n" +
            "MTA4MTI0NFowFTETMBEGA1UEAwwKa3ViZXJuZXRlczBZMBMGByqGSM49AgEGCCqG\n" +
            "SM49AwEHA0IABC5+oc1Oz5iHJ+xzVQs8Pxl9o79+CCFUpgxLkJMFDVmdkIkXn3NJ\n" +
            "iGduna9QmYtoMzQIWUjZNdSA7XZ9+L00ilqjUzBRMB0GA1UdDgQWBBQeJc0fMGaM\n" +
            "kL9c3nnRXfxylCRf+jAfBgNVHSMEGDAWgBQeJc0fMGaMkL9c3nnRXfxylCRf+jAP\n" +
            "BgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0cAMEQCIC/qJUGZ5M03KXi95ikw\n" +
            "mWa8fi1qzUji/gV9lvNEUnIeAiB3RnfWLB+Yk3Z78PttfBG31ZgoG9yjxjHRi2oE\n" +
            "IKyMCw==\n" +
            "-----END CERTIFICATE-----\n" +
            "-----BEGIN CERTIFICATE-----\n" +
            "MIIBgjCCASegAwIBAgIUXnp01mRuD3YtQJmGkm9/06YuxncwCgYIKoZIzj0EAwIw\n" +
            "FTETMBEGA1UEAwwKa3ViZXJuZXRlczAgFw0yNjEyMjUwODEyNDRaGA8yMTI2MTIw\n" +
            "MTA4MTI0NFowFTETMBEGA1UEAwwKa3ViZXJuZXRlczBZMBMGByqGSM49AgEGCCqG\n" +
            "SM49AwEHA0IABBn604EmTLDEwFaw4GLLcuzna2WgBapIwlcRgTyV0ssDqIsOdmry\n" +
            "P6cK8aeYoitxvDLxZiKocjr72Nl01EmSTuujUzBRMB0GA1UdDgQWBBQ4d5Ime48q\n" +
            "7dDdzxVY9cu9xH41wjAfBgNVHSMEGDAWgBQ4d5Ime48q7dDdzxVY9cu9xH41wjAP\n" +
            "BgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0kAMEYCIQDzJDsElSXJs5De+qrX\n" +
            "+9qA5wi1uXa+XnOtGmgJSOJOogIhAO/gMo5D8H5XRmJqwitCOtfMc27yaCfrwk99\n" +
            "UwA4gSzo\n" +
            "-----END CERTIFICATE-----\n";

    @Test
    public void testBundleWithSameSubjectKeepsAllCertificates() throws Exception {
        File bundle = File.createTempFile("ca-bundle", ".crt");
        bundle.deleteOnExit();
        Files.writeString(bundle.toPath(), SAME_SUBJECT_BUNDLE, StandardCharsets.US_ASCII);

        TrustManager[] trustManagers = AbstractStreamProvider.configureCaCert(bundle.getAbsolutePath());

        int accepted = 0;
        for (TrustManager trustManager : trustManagers) {
            if (trustManager instanceof X509TrustManager x509TrustManager) {
                accepted += x509TrustManager.getAcceptedIssuers().length;
            }
        }
        Assert.assertEquals(2, accepted);
    }
}
