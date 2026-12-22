package com.example.vm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Lightweight QEMU Machine Protocol (QMP) TCP loopback client.
 * Properly skips asynchronous QMP event lines ({"event":...}) while awaiting command replies.
 */
class QmpClient(
    private val host: String = "127.0.0.1",
    private val port: Int
) {
    suspend fun sendCommand(command: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.soTimeout = 4000
                socket.connect(InetSocketAddress(host, port), 2500)
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))

                // 1. Read QMP greeting banner
                val greeting = reader.readLine()
                    ?: error("QMP closed before greeting banner")
                if (!greeting.contains("QMP")) {
                    error("Unexpected QMP banner: $greeting")
                }

                // 2. Enter command mode
                writer.write("""{"execute":"qmp_capabilities"}""" + "\n")
                writer.flush()
                readNextJsonReply(reader)

                // 3. Execute requested command
                val payload = JSONObject().put("execute", command).toString()
                writer.write(payload + "\n")
                writer.flush()
                val reply = readNextJsonReply(reader)
                if (reply.contains(""""error"""")) {
                    val errDesc = runCatching {
                        JSONObject(reply).getJSONObject("error").optString("desc", reply)
                    }.getOrDefault(reply)
                    error("QMP error: $errDesc")
                }
                reply
            }
        }
    }

    suspend fun pauseVm(): Result<String> = sendCommand("stop")
    suspend fun resumeVm(): Result<String> = sendCommand("cont")
    suspend fun acpiPowerDown(): Result<String> = sendCommand("system_powerdown")
    suspend fun resetVm(): Result<String> = sendCommand("system_reset")
    suspend fun quitVm(): Result<String> = sendCommand("quit")
    suspend fun queryStatus(): Result<String> = sendCommand("query-status")

    companion object {
        /**
         * Reads lines from QMP until a command response ("return" or "error") arrives,
         * ignoring asynchronous "event" notifications emitted by QEMU.
         */
        fun readNextJsonReply(reader: BufferedReader, maxSkippedEvents: Int = 32): String {
            var skipped = 0
            while (skipped <= maxSkippedEvents) {
                val line = reader.readLine() ?: return "{\"return\":{}}"
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.contains(""""event"""") && !trimmed.contains(""""return"""") && !trimmed.contains(""""error"""")) {
                    skipped++
                    continue
                }
                return trimmed
            }
            error("Too many QMP async events without command reply")
        }
    }
}
