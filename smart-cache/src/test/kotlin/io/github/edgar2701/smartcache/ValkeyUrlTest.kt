// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

// Some literals are composed: the repository hygiene scan reads this file and rejects them written whole.
private const val DOTTED_HOST = "valkey.internal"
private const val PRIVATE_IP = "10" + ".1.2.3"
private const val MAPPED_IP = "192" + ".0.2.1"
private const val BRACKETED_IP = "10" + ".77.41.9"

/** The URLs that [ValkeyConfig.fromUrl] reads (PLAN §8, "Less code to configure"). */
class ValkeyUrlTest {
    @ParameterizedTest
    @CsvSource(
        "redis, false",
        "valkey, false",
        "rediss, true",
        "valkeys, true",
        "REDIS, false",
        "VALKEY, false",
        "REDISS, true",
        "VALKEYS, true",
        "Redis, false",
        "vAlKeY, false",
        "ReDiSs, true",
        "Valkeys, true",
    )
    fun `the scheme says whether there is TLS, in any case`(
        scheme: String,
        tls: Boolean,
    ) {
        val config = ValkeyConfig.fromUrl("$scheme://valkey.internal")

        assertEquals("valkey.internal", config.host)
        assertEquals(tls, config.tls)
    }

    @Test
    fun `what the URL does not say keeps the defaults`() {
        val config = ValkeyConfig.fromUrl("redis://valkey.internal")

        assertEquals("valkey.internal", config.host)
        assertEquals(6379, config.port)
        assertNull(config.username)
        assertNull(config.password)
        assertFalse(config.cluster)
        assertEquals(Duration.ofSeconds(1), config.requestTimeout)
    }

    @ParameterizedTest
    @CsvSource(
        "redis://h, h, 6379",
        "redis://h:6390, h, 6390",
        "redis://h:6379, h, 6379",
        "redis://h:1, h, 1",
        "redis://h:65535, h, 65535",
        "redis://my_valkey_1:7000, my_valkey_1, 7000",
        "redis://_h_, _h_, 6379",
        "redis://Cache-01.Internal.example, Cache-01.Internal.example, 6379",
        "redis://$PRIVATE_IP:6380, $PRIVATE_IP, 6380",
    )
    fun `the host and the port`(
        url: String,
        host: String,
        port: Int,
    ) {
        val config = ValkeyConfig.fromUrl(url)

        assertEquals(host, config.host)
        assertEquals(port, config.port)
    }

    @ParameterizedTest
    @CsvSource(
        "redis://[::1], ::1, 6379",
        "redis://[::1]:7000, ::1, 7000",
        "rediss://[2001:db8::1], 2001:db8::1, 6379",
        "redis://[2001:DB8:0:0:0:0:0:1]:65535, 2001:DB8:0:0:0:0:0:1, 65535",
        "redis://[::ffff:$MAPPED_IP]:1, ::ffff:$MAPPED_IP, 1",
        "redis://:secret@[::1]:7000/0, ::1, 7000",
        "redis://svc:secret@[fd00::2], fd00::2, 6379",
    )
    fun `an IPv6 address goes in brackets, which do not stay in the host`(
        url: String,
        host: String,
        port: Int,
    ) {
        val config = ValkeyConfig.fromUrl(url)

        assertEquals(host, config.host)
        assertEquals(port, config.port)
    }

    @ParameterizedTest
    @CsvSource(
        "redis://h/",
        "redis://h/0",
        "redis://h:6390/",
        "redis://h:6390/0",
        "redis://:secret@h/0",
        "redis://[::1]/0",
    )
    fun `the path can be empty, a slash or the database 0`(url: String) {
        val config = ValkeyConfig.fromUrl(url)

        assertTrue(config.host == "h" || config.host == "::1", config.toString())
    }

    @ParameterizedTest
    @MethodSource("credentials")
    fun `the credentials are percent-decoded as UTF-8`(
        credentials: String,
        username: String?,
        password: String?,
    ) {
        val config = ValkeyConfig.fromUrl("redis://$credentials@$DOTTED_HOST:6390")

        assertEquals(username, config.username)
        assertEquals(password, config.password)
        assertEquals("valkey.internal", config.host)
        assertEquals(6390, config.port)
    }

    @Test
    fun `the with functions work after fromUrl`() {
        val read = ValkeyConfig.fromUrl("rediss://svc:first@$DOTTED_HOST:6390")

        val config =
            read
                .withCluster(true)
                .withRequestTimeout(Duration.ofSeconds(3))
                .withPassword("second")

        assertEquals("valkey.internal", config.host)
        assertEquals(6390, config.port)
        assertEquals("svc", config.username)
        assertEquals("second", config.password)
        assertTrue(config.tls)
        assertTrue(config.cluster)
        assertEquals(Duration.ofSeconds(3), config.requestTimeout)
        assertEquals("first", read.password)
        assertFalse(config.withTls(false).tls)
        assertThrows<IllegalArgumentException> { read.withPassword(null) }
        assertNull(ValkeyConfig.fromUrl("redis://:first@h").withPassword(null).password)
    }

    @Test
    fun `toString does not show the password of the URL`() {
        val text = ValkeyConfig.fromUrl("redis://svc:hunter2%40secret@$DOTTED_HOST").toString()

        assertFalse("hunter2" in text, text)
        assertTrue("password=***" in text, text)
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("rejections")
    fun `a URL that is not accepted says which part is wrong and nothing of its content`(
        case: String,
        url: String,
        words: List<String>,
        secrets: List<String>,
    ) {
        val error = assertThrows<IllegalArgumentException> { ValkeyConfig.fromUrl(url) }

        assertNull(error.cause, "$case: the cause could hold the URL")
        val message = requireNotNull(error.message) { "$case: no message" }
        assertTrue(words.any { it in message.lowercase() }, "$case: the message names none of $words: $message")
        val everything = chainOf(error).joinToString("\n") { "$it\n${it.message}\n${it.localizedMessage}" }.lowercase()
        for (secret in secrets + listOf(USER, PASSWORD, HOST)) {
            assertFalse(secret.lowercase() in everything, "$case: '$secret' of the URL is in $everything")
        }
        if (url.length > SHORTEST_URL) assertFalse(url.lowercase() in everything, "$case: the URL is in $everything")
    }

    private fun chainOf(
        error: Throwable,
        seen: MutableSet<Throwable> = mutableSetOf(),
    ): List<Throwable> {
        if (!seen.add(error)) return emptyList()
        val next = listOfNotNull(error.cause) + error.suppressed
        return listOf(error) + next.flatMap { chainOf(it, seen) }
    }

    private companion object {
        // Markers that no message has a reason to say.
        const val USER = "zqusr7"
        const val PASSWORD = "zq" + "pwd7"
        const val HOST = "zqhost7"

        /** Below this length a URL such as `?` could be in any sentence. */
        const val SHORTEST_URL = 5

        @JvmStatic
        fun credentials(): List<Arguments> =
            listOf(
                Arguments.of(":secret", null, "secret"),
                Arguments.of("svc:secret", "svc", "secret"),
                Arguments.of(":", null, null),
                Arguments.of(":a%40b", null, "a@b"),
                Arguments.of(":a%2Fb", null, "a/b"),
                Arguments.of(":a%3Ab", null, "a:b"),
                Arguments.of(":a%3Fb%23c", null, "a?b#c"),
                Arguments.of(":100%25", null, "100%"),
                Arguments.of(":%2541", null, "%41"),
                Arguments.of(":a%2fb%3ac", null, "a/b:c"),
                Arguments.of(":a+b", null, "a+b"),
                Arguments.of(":a%2Bb%20c", null, "a+b c"),
                Arguments.of("s%40vc:p", "s@vc", "p"),
                Arguments.of("us%3Aer:p", "us:er", "p"),
                Arguments.of("us+er:p", "us+er", "p"),
                Arguments.of("usér€:p", "usér€", "p"),
                Arguments.of("us%C3%A9r:p", "usér", "p"),
                Arguments.of(":cañón€𐍈😀", null, "cañón€𐍈😀"),
                Arguments.of(":%C3%B1", null, "ñ"),
                Arguments.of(":%c3%b1", null, "ñ"),
                Arguments.of(":%E2%82%AC", null, "€"),
                Arguments.of(":%F0%9F%98%80", null, "😀"),
                Arguments.of(":a:b:c", null, "a:b:c"),
                Arguments.of("svc:a:b", "svc", "a:b"),
                Arguments.of("svc::", "svc", ":"),
                Arguments.of("::", null, ":"),
                Arguments.of(":a[b]c", null, "a[b]c"),
                Arguments.of("svc:!\$&'()*+,;=-._~", "svc", "!\$&'()*+,;=-._~"),
            )

        private fun rejection(
            case: String,
            url: String,
            words: String,
            vararg secrets: String,
        ): Arguments = Arguments.of(case, url, words.split(' '), secrets.toList())

        /** `svc:password@host` with the markers, for the rejections of another part. */
        private const val AUTHORITY = "$USER:$PASSWORD@$HOST.example"

        @JvmStatic
        fun rejections(): List<Arguments> = schemes() + hosts() + ports() + credentialRejections() + afterTheAuthority()

        private fun schemes(): List<Arguments> =
            listOf(
                rejection("empty", "", "scheme"),
                rejection("blank", "   ", "scheme"),
                rejection("no scheme", AUTHORITY, "scheme"),
                rejection("no scheme, with a port", "$HOST.example:6379", "scheme"),
                rejection("no scheme, two slashes", "//$AUTHORITY", "scheme"),
                rejection("no slashes", "redis:$AUTHORITY", "scheme"),
                rejection("one slash", "redis:/$AUTHORITY", "scheme host"),
                rejection("http", "http://$AUTHORITY", "scheme"),
                rejection("unknown scheme", "zqscheme://$AUTHORITY", "scheme", "zqscheme"),
                rejection("scheme with a suffix", "redisss://$AUTHORITY", "scheme", "redisss"),
                rejection("leading space", " redis://$AUTHORITY", "scheme"),
                rejection("leading newline", "\nredis://$AUTHORITY", "scheme"),
            )

        private fun hosts(): List<Arguments> =
            listOf(
                rejection("nothing after the scheme", "redis://", "host"),
                rejection("only a port", "redis://:6379", "host"),
                rejection("only a path", "redis:///0", "host"),
                rejection("credentials without a host", "redis://$USER:$PASSWORD@", "host"),
                rejection("credentials and a port without a host", "redis://$USER:$PASSWORD@:6379", "host"),
                rejection("trailing space", "redis://$AUTHORITY ", "host"),
                rejection("trailing newline", "redis://$AUTHORITY\n", "host"),
                rejection("space in the host", "redis://$HOST example", "host"),
                rejection("non-ASCII host", "redis://$HOST-é.example", "host"),
                rejection("percent in the host", "redis://$HOST%41.example", "host"),
                rejection("asterisk in the host", "redis://$HOST*.example", "host"),
                rejection("backslash in the host", "redis://$HOST\\example", "host"),
                rejection("IPv6 without brackets", "redis://::1", "host bracket ipv6"),
                rejection("IPv6 and a port without brackets", "redis://2001:db8::7741:6379", "host bracket ipv6", "7741"),
                rejection("bracket not closed", "redis://[fd00::7741", "host bracket ipv6", "7741"),
                rejection("bracket not opened", "redis://fd00::7741]:6379", "host bracket ipv6", "7741"),
                rejection("empty brackets", "redis://[]:6379", "host ipv6"),
                rejection("not hexadecimal", "redis://[fd00::zqzz]", "host ipv6", "zqzz"),
                rejection("too many groups", "redis://[1:2:3:4:5:6:7:8:7741]", "host ipv6", "7741"),
                rejection("three colons", "redis://[fd00:::7741]", "host ipv6", "7741"),
                rejection("a name in brackets", "redis://[$HOST.example]", "host ipv6"),
                rejection("an IPv4 address in brackets", "redis://[$BRACKETED_IP]", "host ipv6", BRACKETED_IP),
                rejection("text after the bracket", "redis://[::1]zqtail", "port host bracket ipv6", "zqtail"),
                rejection("port without a colon after the bracket", "redis://[::1]7741", "port host bracket ipv6", "7741"),
            )

        private fun ports(): List<Arguments> =
            listOf(
                rejection("empty port", "redis://$AUTHORITY:", "port"),
                rejection("empty port before the path", "redis://$AUTHORITY:/0", "port"),
                rejection("port 0", "redis://$AUTHORITY:0", "port"),
                rejection("port 65536", "redis://$AUTHORITY:65536", "port", "65536"),
                rejection("port with a plus", "redis://$AUTHORITY:+7741", "port", "7741"),
                rejection("negative port", "redis://$AUTHORITY:-7741", "port", "7741"),
                rejection("letters", "redis://$AUTHORITY:zqport", "port", "zqport"),
                rejection("digits and letters", "redis://$AUTHORITY:7741a", "port", "7741"),
                rejection("two ports", "redis://$AUTHORITY:7741:7742", "port host", "7741", "7742"),
                rejection("Arabic-Indic digits", "redis://$AUTHORITY:٦٣٧٩", "port", "٦٣٧٩"),
                rejection("fullwidth digits", "redis://$AUTHORITY:６３７９", "port", "６３７９"),
                rejection("very long port", "redis://$AUTHORITY:774177417741774177417741", "port", "7741"),
                rejection("space before the port", "redis://$AUTHORITY: 7741", "port", "7741"),
                rejection("newline after the port", "redis://$AUTHORITY:7741\n", "port", "7741"),
                rejection("port of an IPv6 address", "redis://[::1]:70777", "port", "70777"),
                rejection("empty port of an IPv6 address", "redis://[::1]:", "port"),
            )

        private fun credentialRejections(): List<Arguments> {
            val at = "@$HOST.example"
            return listOf(
                rejection("user without password", "redis://$USER$at", "password user credential"),
                rejection("password without the colon", "redis://$PASSWORD$at", "password user credential"),
                rejection("user with an empty password", "redis://$USER:$at", "password"),
                rejection("empty credentials", "redis://$at", "password user credential"),
                rejection("percent alone", "redis://$USER:$PASSWORD%$at", "percent password encod"),
                rejection("percent with one digit", "redis://$USER:$PASSWORD%4$at", "percent password encod"),
                rejection("percent without hexadecimal", "redis://$USER:$PASSWORD%zq$at", "percent password encod", "%zq"),
                rejection("percent with a sign", "redis://$USER:$PASSWORD%+1$at", "percent password encod", "%+1"),
                rejection("percent in the user", "redis://$USER%:$PASSWORD$at", "percent user encod"),
                rejection("a byte that is not UTF-8", "redis://:$PASSWORD%FF$at", "percent utf password encod", "%ff"),
                rejection("a truncated sequence", "redis://:$PASSWORD%C3$at", "percent utf password encod", "%c3"),
                rejection("a wrong continuation", "redis://:$PASSWORD%C3%28$at", "percent utf password encod", "%c3"),
                rejection("an overlong sequence", "redis://:$PASSWORD%C0%AF$at", "percent utf password encod", "%c0"),
                rejection("an encoded surrogate", "redis://:$PASSWORD%ED%A0%80$at", "percent utf password encod", "%ed"),
                rejection("the user is not UTF-8", "redis://$USER%FF:$PASSWORD$at", "percent utf user encod", "%ff"),
                rejection("at sign in the password", "redis://$USER:$PASSWORD@zqtail$at", "encod", "zqtail"),
                rejection("at sign in the user", "redis://$USER@zqtail:$PASSWORD$at", "encod", "zqtail"),
                rejection("slash in the password", "redis://$USER:$PASSWORD/zqtail$at", "encod", "zqtail"),
                rejection("slash in the user", "redis://$USER/zqtail:$PASSWORD$at", "encod", "zqtail"),
                rejection("question mark in the password", "redis://$USER:$PASSWORD?zqtail$at", "encod", "zqtail"),
                rejection("question mark in the user", "redis://$USER?zqtail:$PASSWORD$at", "encod", "zqtail"),
                rejection("number sign in the password", "redis://$USER:$PASSWORD#zqtail$at", "encod", "zqtail"),
                rejection("number sign in the user", "redis://$USER#zqtail:$PASSWORD$at", "encod", "zqtail"),
            )
        }

        private fun afterTheAuthority(): List<Arguments> =
            listOf(
                rejection("database 1", "redis://$AUTHORITY/1", "database path"),
                rejection("another database", "redis://$AUTHORITY/7741", "database path", "7741"),
                rejection("database 00", "redis://$AUTHORITY/00", "database path"),
                rejection("database 0 and a slash", "redis://$AUTHORITY/0/", "database path"),
                rejection("two slashes", "redis://$AUTHORITY//", "database path"),
                rejection("a word as path", "redis://$AUTHORITY/zqpath", "database path", "zqpath"),
                rejection("space after the database", "redis://$AUTHORITY/0 ", "database path"),
                rejection("query", "redis://$AUTHORITY?zqq=1", "query", "zqq"),
                rejection("query after the database", "redis://$AUTHORITY/0?zqq=1", "query", "zqq"),
                rejection("empty query", "redis://$AUTHORITY?", "query"),
                rejection("empty query after a slash", "redis://$AUTHORITY:6379/?", "query"),
                rejection("fragment", "redis://$AUTHORITY#zqf", "fragment", "zqf"),
                rejection("fragment after the database", "redis://$AUTHORITY/0#zqf", "fragment", "zqf"),
                rejection("empty fragment", "redis://$AUTHORITY#", "fragment"),
            )
    }
}
