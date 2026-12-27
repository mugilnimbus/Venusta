package com.venusta.server.http

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import java.net.InetAddress

/**
 * Who sent a request, when it came through the Tailscale proxy (Issues #4 and #5).
 *
 * Tailscale serve proxies every tailnet request from one container, so the remote address alone is the same for
 * every phone. Serve adds `X-Forwarded-For` (the client's tailnet address) and, for a device owned by a person,
 * `Tailscale-User-Login`; it removes those headers when a client sends them. Both are trusted only when the request
 * really comes from the proxy host, so a client on any other path cannot choose its own identity.
 */
internal class TrustedProxy(private val host: String?, private val ownerLogin: String?) {
    @Volatile private var addresses: Set<String> = emptySet()
    @Volatile private var resolvedAt = 0L

    private fun proxyAddresses(): Set<String> {
        val name = host?.takeIf { it.isNotBlank() } ?: return emptySet()
        val now = System.currentTimeMillis()
        if (now - resolvedAt > RESOLVE_EVERY_MILLIS) {
            // The proxy container can get a new address after a restart; an unresolvable name trusts nothing.
            addresses = runCatching { InetAddress.getAllByName(name).mapTo(hashSetOf()) { it.hostAddress } }.getOrDefault(emptySet())
            resolvedAt = now
        }
        return addresses
    }

    fun isProxied(remoteAddress: String): Boolean = remoteAddress in proxyAddresses()

    /** The key a rate limit counts against: the Tailscale login, else the tailnet address, else the remote address. */
    fun clientKey(remoteAddress: String, header: (String) -> String?): String {
        if (!isProxied(remoteAddress)) return remoteAddress.ifBlank { "unknown" }
        header(USER_LOGIN)?.trim()?.takeIf { it.isNotEmpty() }?.let { return "ts-user:${it.lowercase()}" }
        header(FORWARDED_FOR)?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }?.let { return "ts-addr:$it" }
        return remoteAddress
    }

    /**
     * The owner dashboard: open on the server computer itself, and through Tailscale only for the owner's login.
     * With no owner login configured, it is closed through Tailscale.
     */
    fun dashboardAllowed(remoteAddress: String, header: (String) -> String?): Boolean {
        if (!isProxied(remoteAddress)) return true
        val owner = ownerLogin?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return header(USER_LOGIN)?.trim().equals(owner, ignoreCase = true)
    }

    companion object {
        const val USER_LOGIN = "Tailscale-User-Login"
        const val FORWARDED_FOR = "X-Forwarded-For"
        private const val RESOLVE_EVERY_MILLIS = 60_000L
    }
}

/** The proxy of this server. Until it is set, no proxy is trusted. */
internal val TrustedProxyKey = AttributeKey<TrustedProxy>("trustedProxy")

internal val ApplicationCall.trustedProxy: TrustedProxy get() = application.attributes.getOrNull(TrustedProxyKey) ?: TrustedProxy(null, null)

/** The rate-limit key of the client: its own identity behind the Tailscale proxy (Issue #4), else its address. */
internal fun ApplicationCall.clientAddress(): String = trustedProxy.clientKey(request.local.remoteAddress) { request.headers[it] }

internal fun isDashboardPath(path: String): Boolean = path == "/dashboard" || path.startsWith("/dashboard/") || path.startsWith("/v1/dashboard/")
