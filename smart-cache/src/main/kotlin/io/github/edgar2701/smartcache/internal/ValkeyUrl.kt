// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.ValkeyConfig
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

// By hand, not with `java.net.URI`: it does not read a host with `_`, and its errors hold the whole URL.
// No message here holds a part of the URL.

/** The configuration that [url] describes; see [ValkeyConfig.fromUrl]. */
internal fun valkeyConfigOf(url: String): ValkeyConfig {
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
    val tls =
        when (scheme) {
            "redis", "valkey" -> false
            "rediss", "valkeys" -> true
            else -> reject("the scheme must be redis, rediss, valkey or valkeys, followed by ://")
        }
    val rest = url.substringAfter("://")
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
    val afterAuthority = rest.substring(authority.length)
    // A '/', '?' or '#' of the credentials would end the authority early, and leave their '@' behind.
    require('@' !in afterAuthority && authority.count { it == '@' } <= 1) {
        "Invalid Valkey URL: percent-encode every @, /, ? and # of the user and the password"
    }
    val (host, port) = hostAndPort(authority.substringAfter('@'))
    checkPath(afterAuthority)
    val config = ValkeyConfig.host(host).withPort(port).withTls(tls)
    return if ('@' in authority) config.withCredentialsOf(authority.substringBefore('@')) else config
}

private fun ValkeyConfig.withCredentialsOf(userInfo: String): ValkeyConfig {
    require(':' in userInfo) { "Invalid Valkey URL: the credentials need a ':' before the password" }
    val username = decode(userInfo.substringBefore(':'))
    val password = decode(userInfo.substringAfter(':'))
    if (username.isEmpty()) return withPassword(password.ifEmpty { null })
    require(password.isNotEmpty()) { "Invalid Valkey URL: a user needs a password" }
    return withCredentials(username, password)
}

private fun hostAndPort(text: String): Pair<String, Int> {
    if (text.startsWith('[')) {
        require(']' in text) { "Invalid Valkey URL: the bracket of the IPv6 host is not closed" }
        val host = text.substring(1).substringBefore(']')
        require(isIpv6(host)) { "Invalid Valkey URL: the host in brackets is not a valid IPv6 address" }
        val after = text.substringAfter(']')
        require(after.isEmpty() || after.startsWith(':')) {
            "Invalid Valkey URL: only a port can follow the bracket of the host"
        }
        return host to if (after.isEmpty()) DEFAULT_PORT else portOf(after.substring(1))
    }
    require(text.count { it == ':' } <= 1) {
        "Invalid Valkey URL: more than one ':' after the host; an IPv6 address goes in brackets"
    }
    val host = text.substringBefore(':')
    require(HOST.matches(host)) { "Invalid Valkey URL: the host must be ASCII letters, digits, '.', '-' or '_'" }
    return host to if (':' in text) portOf(text.substringAfter(':')) else DEFAULT_PORT
}

private fun portOf(text: String): Int {
    val port = if (DIGITS.matches(text)) text.toIntOrNull() else null
    require(port != null && port in 1..65535) { "Invalid Valkey URL: the port must be a number from 1 to 65535" }
    return port
}

/** An IPv6 address, checked by its text alone: nothing here can look a name up. */
private fun isIpv6(address: String): Boolean {
    // The last 32 bits can be written as an IPv4 address, which stands for two groups.
    val last = address.substringAfterLast(':')
    val hexOnly = if (':' in address && IPV4.matches(last)) address.dropLast(last.length) + "0:0" else address
    val halves = hexOnly.split("::")
    if (halves.size > 2) return false
    val groups = halves.filter { it.isNotEmpty() }.flatMap { it.split(':') }
    return groups.all(HEX_GROUP::matches) && if (halves.size == 1) groups.size == 8 else groups.size <= 7
}

private fun checkPath(afterAuthority: String) {
    if (afterAuthority in ACCEPTED_PATHS) return
    when (afterAuthority.firstOrNull { it == '?' || it == '#' }) {
        '?' -> reject("a query is not accepted")
        '#' -> reject("a fragment is not accepted")
        else -> reject("the path can only be empty, / or the database /0")
    }
}

/** Percent-decodes [text] as strict UTF-8. Every other character, `+` included, stays as it is. */
private fun decode(text: String): String {
    require(!LOOSE_PERCENT.containsMatchIn(text)) {
        "Invalid Valkey URL: a '%' of the user or password is not followed by two hexadecimal digits"
    }
    return ENCODED_RUN.replace(text) { run ->
        val bytes =
            run.value
                .chunked(3)
                .map { it.substring(1).toInt(16).toByte() }
                .toByteArray()
        try {
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            reject("the percent-encoded bytes of the user or password are not UTF-8")
        }
    }
}

private fun reject(problem: String): Nothing = throw IllegalArgumentException("Invalid Valkey URL: $problem")

private const val DEFAULT_PORT = 6379
private val ACCEPTED_PATHS = setOf("", "/", "/0")
private val HOST = Regex("[A-Za-z0-9._-]+")
private val DIGITS = Regex("[0-9]+")
private val HEX_GROUP = Regex("[0-9A-Fa-f]{1,4}")
private const val OCTET = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
private val IPV4 = Regex("($OCTET\\.){3}$OCTET")
private val LOOSE_PERCENT = Regex("%(?![0-9A-Fa-f]{2})")
private val ENCODED_RUN = Regex("(%[0-9A-Fa-f]{2})+")
