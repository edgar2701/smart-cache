// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.BaseClient
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

/**
 * Task 10.5, point 3: a cluster client that [GlideConnection.ensureClient] creates while `close()` runs, or while its
 * caller is cancelled, is closed.
 */
class LateClientCloseTest {
    private fun TestScope.connection(
        beforeClientKept: () -> Unit = {},
        connector: () -> BaseClient,
    ): GlideConnection {
        val seeds =
            SeedCheck({ listOf(InetSocketAddress.createUnresolved("seed", 1)) }, { true }, StandardTestDispatcher(testScheduler))
        return GlideConnection(
            ValkeyConfig.host("seed").withCluster(true),
            null,
            seeds,
            null,
            beforeClientKept = beforeClientKept,
            connector = connector,
        )
    }

    @Test
    fun `a client created while the caller is cancelled is closed`() =
        runTest {
            val client = FakeGlideClient()
            lateinit var caller: Job
            val connection =
                connection {
                    caller.cancel()
                    client
                }

            caller = launch { connection.ensureClient() }
            caller.join()
            assertTrue(caller.isCancelled)
            connection.close()

            assertEquals(1, client.closes(), "the client created for a cancelled caller was left open")
        }

    @Test
    fun `a close between the check of closed and keeping the client leaves the client closed`() =
        runTest {
            val client = FakeGlideClient()
            lateinit var connection: GlideConnection
            connection = connection(beforeClientKept = { connection.close() }) { client }

            connection.ensureClient()

            assertEquals(1, client.closes(), "the client kept after close() was not closed exactly once")
            val store = GlideL2Store(connection)
            for (call in listOf<suspend () -> Unit>({ store.get("app:users:1") }, { store.delete("app:users:1") })) {
                val thrown = runCatching { call() }.exceptionOrNull()
                assertTrue(thrown is L2StoreException && thrown.unavailable, "got $thrown")
            }
        }

    /** Guard. */
    @Test
    fun `a client created while close runs is closed`() =
        runTest {
            val client = FakeGlideClient()
            lateinit var connection: GlideConnection
            connection =
                connection {
                    connection.close()
                    client
                }

            connection.ensureClient()

            assertEquals(1, client.closes())
        }

    /** Guard. */
    @Test
    fun `a client created normally stays open until close`() =
        runTest {
            val client = FakeGlideClient()
            var created = 0
            val connection =
                connection {
                    created++
                    client
                }

            connection.ensureClient()
            connection.ensureClient()
            assertEquals(1, created)
            assertEquals(0, client.closes())
            connection.close()

            assertEquals(1, client.closes())
        }
}
