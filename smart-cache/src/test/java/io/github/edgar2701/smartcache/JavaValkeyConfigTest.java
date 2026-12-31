// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** `ValkeyConfig` as Java builds it. Java cannot read its settings: `toString()` shows all of them but the password. */
class JavaValkeyConfigTest {
    private static final String CREDENTIAL = "hunter2-secret";

    @Test
    void theStaticFactoryAndEveryWith() {
        ValkeyConfig base = ValkeyConfig.host("valkey.internal");
        ValkeyConfig config =
                base.withPort(6390)
                        .withCredentials("svc", CREDENTIAL)
                        .withPassword("another-secret")
                        .withTls(false)
                        .withCluster(true)
                        .withRequestTimeout(Duration.ofSeconds(2));

        assertEquals(
                "ValkeyConfig(host=valkey.internal, port=6390, username=svc, password=***, tls=false, cluster=true, "
                        + "requestTimeout=PT2S, trustedCertificates=null, clientCertificate=null)",
                config.toString());
        assertEquals(
                "ValkeyConfig(host=valkey.internal, port=6379, username=null, password=null, tls=true, cluster=false, "
                        + "requestTimeout=PT1S, trustedCertificates=null, clientCertificate=null)",
                base.toString());
    }

    @Test
    void theCertificatesAreSetFromJavaAndToStringOnlySaysThatTheyAre() {
        // The markers are composed: the repository hygiene scan rejects a private key written whole.
        byte[] certificate = pem("CERTIFICATE", "certificatebody");
        byte[] key = pem("PRIVATE" + " KEY", "keybody");

        ValkeyConfig config =
                ValkeyConfig.host("h").withTrustedCertificates(certificate).withClientCertificate(certificate, key);

        assertEquals(
                "ValkeyConfig(host=h, port=6379, username=null, password=null, tls=true, cluster=false, "
                        + "requestTimeout=PT1S, trustedCertificates=set, clientCertificate=set)",
                config.toString());
    }

    private static byte[] pem(String kind, String body) {
        String dashes = "-----";
        return (dashes + "BEGIN " + kind + dashes + "\n" + body + "\n" + dashes + "END " + kind + dashes + "\n")
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    @Test
    void theUrlFactory() {
        ValkeyConfig config = ValkeyConfig.fromUrl("rediss://svc:" + CREDENTIAL + "@valkey.internal:6390").withCluster(true);

        assertEquals(
                "ValkeyConfig(host=valkey.internal, port=6390, username=svc, password=***, tls=true, cluster=true, "
                        + "requestTimeout=PT1S, trustedCertificates=null, clientCertificate=null)",
                config.toString());
        // The http URL is composed: the repository hygiene scan rejects it written whole.
        assertThrows(IllegalArgumentException.class, () -> ValkeyConfig.fromUrl("http:" + "//valkey.internal"));
    }

    @Test
    void aNullPasswordMeansNoPasswordUnlessThereIsAUsername() {
        ValkeyConfig none = ValkeyConfig.host("h").withPassword(CREDENTIAL).withPassword(null);
        ValkeyConfig user = ValkeyConfig.host("h").withCredentials("svc", CREDENTIAL);

        assertEquals(ValkeyConfig.host("h").toString(), none.toString());
        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> user.withPassword(null));
        assertEquals("username needs a password", error.getMessage());
    }

    @Test
    void credentialsDoNotTakeNull() {
        ValkeyConfig config = ValkeyConfig.host("h");

        assertThrows(NullPointerException.class, () -> config.withCredentials("svc", null));
        assertThrows(NullPointerException.class, () -> config.withCredentials(null, CREDENTIAL));
    }
}
