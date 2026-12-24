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
                        + "requestTimeout=PT2S)",
                config.toString());
        assertEquals(
                "ValkeyConfig(host=valkey.internal, port=6379, username=null, password=null, tls=true, cluster=false, "
                        + "requestTimeout=PT1S)",
                base.toString());
    }

    @Test
    void nullIsRejected() {
        ValkeyConfig config = ValkeyConfig.host("h");

        assertThrows(NullPointerException.class, () -> config.withPassword(null));
        assertThrows(NullPointerException.class, () -> config.withCredentials("svc", null));
        assertThrows(NullPointerException.class, () -> config.withCredentials(null, CREDENTIAL));
    }
}
