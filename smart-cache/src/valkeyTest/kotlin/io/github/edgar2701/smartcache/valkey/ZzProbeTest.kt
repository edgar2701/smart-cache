// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import glide.api.GlideClusterClient
import glide.api.models.GlideString.gs
import glide.api.models.configuration.GlideClusterClientConfiguration
import glide.api.models.configuration.NodeAddress
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class ZzProbeTest {
    private fun kind(block: () -> Any?): String =
        try {
            block()
            "ok"
        } catch (e: Throwable) {
            val c = (e.cause ?: e)
            "${c.javaClass.simpleName}:${c.message?.take(60)}"
        }

    @Test
    fun onePrimaryDown() {
        ClusterValkey.start().use { c ->
            val client =
                GlideClusterClient
                    .createClient(
                        GlideClusterClientConfiguration
                            .builder()
                            .address(
                                NodeAddress
                                    .builder()
                                    .host("127.0.0.1")
                                    .port(c.port)
                                    .build(),
                            ).useTLS(false)
                            .requestTimeout(1000)
                            .build(),
                    ).get(40, TimeUnit.SECONDS)
            val keys = (0 until 12).map { "app:c:$it" }
            keys.forEach { client.set(gs(it), gs("v")).get(5, TimeUnit.SECONDS) }
            val victim = c.nodePorts.last()
            val owners = keys.associateWith { c.cli("cluster", "keyslot", it) }
            println("PROBE slots $owners; nodes:\n" + c.cli("cluster", "nodes"))
            c.stopNode(victim)
            for (round in 0 until 4) {
                for (k in keys) {
                    println(
                        "PROBE r$round $k get=${kind {
                            client
                                .get(
                                    gs(k),
                                ).get(
                                    5,
                                    TimeUnit.SECONDS,
                                )
                        }} del=${kind {
                            client
                                .del(
                                    arrayOf(gs(k)),
                                ).get(5, TimeUnit.SECONDS)
                        }} set=${kind { client.set(gs(k), gs("v")).get(5, TimeUnit.SECONDS) }}",
                    )
                }
                println(
                    "PROBE r$round ping=${kind {
                        client.ping().get(
                            5,
                            TimeUnit.SECONDS,
                        )
                    }} publish=${kind { client.publish(gs("m"), gs("app:inv")).get(5, TimeUnit.SECONDS) }}",
                )
                Thread.sleep(2000)
            }
            c.startNode(victim)
            println("PROBE after start get=${kind { client.get(gs(keys[0])).get(5, TimeUnit.SECONDS) }}")
            client.close()
        }
    }
}
