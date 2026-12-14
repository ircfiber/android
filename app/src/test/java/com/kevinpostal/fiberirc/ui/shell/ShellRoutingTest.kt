package com.kevinpostal.fiberirc.ui.shell

import com.kevinpostal.fiberirc.data.irc.AppForegroundMonitoring
import com.kevinpostal.fiberirc.data.irc.ConnectionEvent
import com.kevinpostal.fiberirc.data.irc.ConnectionSettings
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcEncryptionConfig
import com.kevinpostal.fiberirc.data.irc.IrcTransport
import com.kevinpostal.fiberirc.data.irc.PathMonitoring
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

private class RoutingTransport : IrcTransport {
    override val events: Flow<ConnectionEvent> = emptyFlow()
    override fun connect(host: String, port: Int, tls: Boolean) = Unit
    override fun send(line: String) = Unit
    override fun disconnect() = Unit
}

private class RoutingPath : PathMonitoring {
    override var isSatisfied = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() = Unit
    override fun cancel() = Unit
}

private class RoutingForeground : AppForegroundMonitoring {
    override var isForeground = true
    override var isActive = true
    override var onChange: ((Boolean) -> Unit)? = null
    override fun start() = Unit
    override fun cancel() = Unit
}

/**
 * Link routing across servers: a notification tap for server B resolves to B's client while A is
 * selected, and every link kind (buffer taps, shortcuts, joins, App Links) shares the one client rule.
 */
class ShellRoutingTest {
    private val made = ArrayList<IrcClient>()
    private fun client(networkId: String, networkName: String): IrcClient {
        val c = IrcClient(
            ConnectionSettings(nick = "t", realName = "t", networkId = networkId, networkName = networkName),
            RoutingTransport(),
            RoutingPath(),
            RoutingForeground(),
            Dispatchers.Unconfined,
            encryption = IrcEncryptionConfig.Plaintext,
        )
        made += c
        return c
    }

    @After
    fun tearDown() {
        made.forEach { it.dispose() }
        made.clear()
    }

    @Test
    fun bufferTapForServerBRoutesToBWhileAIsSelected() {
        val a = client("net-a", "Alpha")
        val b = client("net-b", "Beta")
        // `openBuffer`'s client lookup, with A "selected" (first in the list).
        assertSame(b, routeClient(listOf(a, b), "net-b"))
        assertSame(a, routeClient(listOf(a, b), "net-a"))
    }

    @Test
    fun everyLinkKindSharesTheOneClientRule() {
        val a = client("net-a", "Alpha")
        val b = client("net-b", "Beta")
        val clients = listOf(a, b)
        // Join links (chat links, irc:// routes) used to match the raw id only.
        assertSame(b, routeClient(clients, "net-b"))
        // Unknown networks resolve to nothing (the link waits for the client).
        assertNull(routeClient(clients, "net-c"))
        // An empty id still matches the direct-ircd fallback client, as before.
        val direct = client("", "Direct")
        assertSame(direct, routeClient(listOf(a, direct), ""))
    }

    @Test
    fun idFreeFallbackMatchesByNetworkName() {
        val a = client("", "Alpha")
        val b = client("", "Beta")
        // Both ids are empty: the network key (the name) tells them apart.
        assertSame(b, routeClient(listOf(a, b), "Beta"))
        assertSame(a, routeClient(listOf(a, b), "Alpha"))
    }
}
