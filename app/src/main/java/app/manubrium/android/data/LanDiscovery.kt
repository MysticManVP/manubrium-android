package app.manubrium.android.data

import android.content.Context
import android.net.wifi.WifiManager
import app.manubrium.android.core.Discovery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** What a server answers to "Who is JellyfinServer?", or null for anything else. */
internal fun readReply(text: String): Discovery.Found? {
    val reply = runCatching { Json.parseToJsonElement(text) }.getOrNull().obj() ?: return null
    val address = reply.text("Address")?.trimEnd('/')?.takeIf { it.toHttpUrlOrNull() != null } ?: return null
    return Discovery.Found(address, reply.text("Name")?.take(80)?.ifBlank { null } ?: address, reply.text("Id") ?: address)
}

/** Asks the local network for servers. Many networks block this, so an empty list proves nothing. */
class LanDiscovery(private val context: Context) : Discovery {
    override fun find(): Flow<List<Discovery.Found>> = flow {
        // some phones drop broadcasts without this
        val lock = runCatching {
            context.applicationContext.getSystemService(WifiManager::class.java).createMulticastLock("discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val found = LinkedHashMap<String, Discovery.Found>()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 300
                val question = "Who is JellyfinServer?".toByteArray()
                val buffer = ByteArray(4096)
                repeat(3) {
                    for (address in broadcasts()) runCatching { socket.send(DatagramPacket(question, question.size, address, 7359)) }
                    val until = System.nanoTime() + 1_200_000_000
                    while (System.nanoTime() < until) {
                        currentCoroutineContext().ensureActive()
                        val answer = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(answer)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        val server = readReply(String(answer.data, 0, answer.length)) ?: continue
                        if (found.put(server.id, server) == null) emit(found.values.toList())
                    }
                }
            }
        } catch (_: java.io.IOException) {
            // no network
        } finally {
            runCatching { lock?.release() }
        }
    }.flowOn(Dispatchers.IO)

    private fun broadcasts(): Set<InetAddress> = buildSet {
        add(InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)))
        runCatching {
            for (network in NetworkInterface.getNetworkInterfaces()) {
                if (network.isUp && !network.isLoopback) network.interfaceAddresses.mapNotNullTo(this) { it.broadcast }
            }
        }
    }
}
