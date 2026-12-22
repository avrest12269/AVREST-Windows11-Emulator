package com.example.vm

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

sealed interface VncConnectionState {
    data object Disconnected : VncConnectionState
    data class Connecting(val attempt: Int = 1) : VncConnectionState
    data class Connected(val width: Int, val height: Int, val desktopName: String) : VncConnectionState
    data class Failed(val reason: String) : VncConnectionState
}

object X11Keysyms {
    const val ESC = 0xFF1B
    const val BACKSPACE = 0xFF08
    const val TAB = 0xFF09
    const val RETURN = 0xFF0D
    const val CTRL_L = 0xFFE3
    const val ALT_L = 0xFFE9
    const val SHIFT_L = 0xFFE1
    const val SUPER_L = 0xFFEB
    const val DELETE = 0xFFFF
    const val F10 = 0xFFC7

    fun fromChar(ch: Char): Int = when (ch) {
        '\n', '\r' -> RETURN
        '\t' -> TAB
        '\b' -> BACKSPACE
        else -> ch.code
    }
}

/**
 * RFB 3.8 (VNC) client for loopback QEMU framebuffer output (127.0.0.1:590x).
 * Includes connection retry while QEMU initializes, Raw encoding (0),
 * DesktopSize pseudo-encoding (-223) dynamic resolution changes, bounds-checked
 * rect rendering, pointer/mouse events, and X11 keysym keyboard events.
 */
class VncClient {
    private val _state = MutableStateFlow<VncConnectionState>(VncConnectionState.Disconnected)
    val state: StateFlow<VncConnectionState> = _state.asStateFlow()

    private val _frame = MutableStateFlow<ImageBitmap?>(null)
    val frame: StateFlow<ImageBitmap?> = _frame.asStateFlow()

    private val _receivedFrameCount = MutableStateFlow(0)
    val receivedFrameCount: StateFlow<Int> = _receivedFrameCount.asStateFlow()

    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var output: DataOutputStream? = null
    @Volatile
    private var framebufferWidth = 0
    @Volatile
    private var framebufferHeight = 0
    @Volatile
    private var buttonMask = 0
    @Volatile
    private var manuallyClosed = false

    suspend fun connectAndStream(
        host: String = "127.0.0.1",
        port: Int,
        maxRetries: Int = 25,
        retryDelayMs: Long = 600L
    ) = withContext(Dispatchers.IO) {
        manuallyClosed = false
        try {
            var connectedSocket: Socket? = null
            var lastError: Exception? = null
            for (attempt in 1..maxRetries) {
                if (!isActive || manuallyClosed) return@withContext
                _state.value = VncConnectionState.Connecting(attempt)
                try {
                    val s = Socket()
                    s.connect(InetSocketAddress(host, port), 1500)
                    s.soTimeout = 15_000
                    connectedSocket = s
                    break
                } catch (e: Exception) {
                    lastError = e
                    delay(retryDelayMs)
                }
            }

            val s = connectedSocket ?: throw (lastError ?: IllegalStateException("Timed out waiting for QEMU VNC port $port"))
            socket = s
            val input = DataInputStream(s.getInputStream())
            val out = DataOutputStream(s.getOutputStream())
            output = out

            // 1. ProtocolVersion handshake
            val serverVersion = ByteArray(12)
            input.readFully(serverVersion)
            out.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
            out.flush()

            // 2. Security types (accept SecurityType None = 1)
            val numTypes = input.readUnsignedByte()
            if (numTypes == 0) {
                val reasonLen = input.readInt()
                val reason = ByteArray(reasonLen.coerceIn(0, 256))
                input.readFully(reason)
                throw IllegalStateException(String(reason))
            }
            val types = ByteArray(numTypes)
            input.readFully(types)
            if (types.none { it.toInt() == 1 }) {
                throw IllegalStateException("VNC server requires authentication (type != None)")
            }
            out.writeByte(1) // None auth
            out.flush()

            val securityResult = input.readInt()
            if (securityResult != 0) {
                throw IllegalStateException("VNC security handshake failed: $securityResult")
            }

            // 3. ClientInit (shared = 1)
            out.writeByte(1)
            out.flush()

            // 4. ServerInit
            framebufferWidth = input.readUnsignedShort().coerceIn(1, 4096)
            framebufferHeight = input.readUnsignedShort().coerceIn(1, 4096)
            val pixelFormat = ByteArray(16)
            input.readFully(pixelFormat)
            val nameLen = input.readInt()
            val nameBytes = ByteArray(nameLen.coerceIn(0, 256))
            input.readFully(nameBytes)
            val desktopName = String(nameBytes, Charsets.UTF_8)

            // Request 32bpp little-endian RGBX pixel format
            sendSetPixelFormat(out)
            // Advertise Raw (0) + DesktopSize pseudo-encoding (-223) for UEFI -> Windows resizes
            out.writeByte(2) // SetEncodings
            out.writeByte(0) // padding
            out.writeShort(2) // count
            out.writeInt(0)     // Raw
            out.writeInt(-223)  // DesktopSize pseudo-encoding
            out.flush()

            var bitmap = Bitmap.createBitmap(framebufferWidth, framebufferHeight, Bitmap.Config.ARGB_8888)
            _state.value = VncConnectionState.Connected(framebufferWidth, framebufferHeight, desktopName)

            requestUpdate(out, incremental = false)
            while (isActive && !s.isClosed && !manuallyClosed) {
                val msgType = try {
                    input.readUnsignedByte()
                } catch (_: java.net.SocketTimeoutException) {
                    // Idle screen: ask QEMU for incremental update to keep stream alive
                    requestUpdate(out, incremental = true)
                    continue
                }

                when (msgType) {
                    0 -> { // FramebufferUpdate
                        input.readByte() // padding
                        val numRects = input.readUnsignedShort()
                        var dirty = false
                        for (r in 0 until numRects) {
                            val rx = input.readUnsignedShort()
                            val ry = input.readUnsignedShort()
                            val rw = input.readUnsignedShort()
                            val rh = input.readUnsignedShort()
                            val encoding = input.readInt()

                            if (encoding == -223) {
                                // Dynamic DesktopSize resize (e.g. UEFI 800x600 -> Win11 1280x720)
                                val newW = rw.coerceIn(1, 4096)
                                val newH = rh.coerceIn(1, 4096)
                                framebufferWidth = newW
                                framebufferHeight = newH
                                bitmap = Bitmap.createBitmap(newW, newH, Bitmap.Config.ARGB_8888)
                                _state.value = VncConnectionState.Connected(newW, newH, desktopName)
                                dirty = false
                                requestUpdate(out, incremental = false)
                            } else if (encoding == 0 && rw > 0 && rh > 0) {
                                val rowBytes = ByteArray(rw * 4)
                                val safeW = (framebufferWidth - rx).coerceAtLeast(0).coerceAtMost(rw)
                                val safeH = (framebufferHeight - ry).coerceAtLeast(0).coerceAtMost(rh)
                                val pixels = if (safeW > 0 && safeH > 0) IntArray(safeW * safeH) else null
                                for (row in 0 until rh) {
                                    input.readFully(rowBytes)
                                    if (pixels != null && row < safeH) {
                                        val base = row * safeW
                                        for (col in 0 until safeW) {
                                            val i = col * 4
                                            val b = rowBytes[i].toInt() and 0xFF
                                            val g = rowBytes[i + 1].toInt() and 0xFF
                                            val red = rowBytes[i + 2].toInt() and 0xFF
                                            pixels[base + col] = (0xFF shl 24) or (red shl 16) or (g shl 8) or b
                                        }
                                    }
                                }
                                if (pixels != null) {
                                    bitmap.setPixels(pixels, 0, safeW, rx, ry, safeW, safeH)
                                    dirty = true
                                }
                            }
                        }
                        if (dirty) {
                            _frame.value = bitmap.copy(Bitmap.Config.ARGB_8888, false).asImageBitmap()
                            _receivedFrameCount.value += 1
                        }
                        requestUpdate(out, incremental = true)
                    }
                    2 -> Unit // Bell
                    3 -> { // ServerCutText
                        input.skipBytes(3)
                        val len = input.readInt()
                        if (len > 0) input.skipBytes(len)
                    }
                }
            }
        } catch (e: Exception) {
            if (!manuallyClosed) {
                Log.w("VncClient", "VNC disconnected: ${e.message}")
                _state.value = VncConnectionState.Failed(e.localizedMessage ?: "VNC connection closed")
            }
        } finally {
            disconnect()
        }
    }

    private fun sendSetPixelFormat(out: DataOutputStream) {
        out.writeByte(0)
        out.writeByte(0); out.writeByte(0); out.writeByte(0)
        out.writeByte(32); out.writeByte(24); out.writeByte(0); out.writeByte(1)
        out.writeShort(255); out.writeShort(255); out.writeShort(255)
        out.writeByte(16); out.writeByte(8); out.writeByte(0)
        out.writeByte(0); out.writeByte(0); out.writeByte(0)
        out.flush()
    }

    private fun requestUpdate(out: DataOutputStream, incremental: Boolean) {
        runCatching {
            synchronized(out) {
                out.writeByte(3)
                out.writeByte(if (incremental) 1 else 0)
                out.writeShort(0); out.writeShort(0)
                out.writeShort(framebufferWidth)
                out.writeShort(framebufferHeight)
                out.flush()
            }
        }
    }

    suspend fun sendPointer(normX: Float, normY: Float, buttons: Int = buttonMask) =
        withContext(Dispatchers.IO) {
            val out = output ?: return@withContext
            val w = framebufferWidth
            val h = framebufferHeight
            if (w <= 0 || h <= 0) return@withContext
            val x = (normX.coerceIn(0f, 1f) * (w - 1)).toInt()
            val y = (normY.coerceIn(0f, 1f) * (h - 1)).toInt()
            buttonMask = buttons
            runCatching {
                synchronized(out) {
                    out.writeByte(5)
                    out.writeByte(buttons)
                    out.writeShort(x)
                    out.writeShort(y)
                    out.flush()
                }
            }
        }

    suspend fun sendKey(keysym: Int, down: Boolean) = withContext(Dispatchers.IO) {
        val out = output ?: return@withContext
        runCatching {
            synchronized(out) {
                out.writeByte(4)
                out.writeByte(if (down) 1 else 0)
                out.writeShort(0)
                out.writeInt(keysym)
                out.flush()
            }
        }
    }

    suspend fun tapKey(keysym: Int) {
        sendKey(keysym, true)
        sendKey(keysym, false)
    }

    suspend fun sendKeyCombo(keysyms: List<Int>) {
        keysyms.forEach { sendKey(it, true) }
        keysyms.asReversed().forEach { sendKey(it, false) }
    }

    fun disconnect() {
        manuallyClosed = true
        runCatching { socket?.close() }
        socket = null
        output = null
        if (_state.value !is VncConnectionState.Failed) {
            _state.value = VncConnectionState.Disconnected
        }
        _receivedFrameCount.value = 0
    }
}
