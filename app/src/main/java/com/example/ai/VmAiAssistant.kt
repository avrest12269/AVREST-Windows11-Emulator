package com.example.ai

import android.util.Log
import com.example.data.DiskBus
import com.example.data.DisplayResolution
import com.example.data.RecommendedVmProfile
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "VmAiAssistant"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private const val SYSTEM_INSTRUCTION_TEXT = """
You are AVREST AI, an expert virtualization engineer inside AVREST Windows 11 Emulator for Android ARM64.
Be brutally honest and technically accurate:
- Never pretend a UI skin is a running Windows OS.
- Explain real Android constraints clearly (e.g., lack of /dev/kvm without root/kernel support forcing TCG emulation, Android Low Memory Killer RAM limits, bundling libqemu-system-aarch64.so and QEMU_EFI.fd via GitHub Actions rather than downloading binaries at runtime).
- Tailor RAM, CPU cores, disk size, display resolution, and QEMU flags strictly to the user's real device hardware telemetry provided in the context.
- Keep answers concise, structured with short bullets or exact QEMU flags, and immediately actionable.
"""

class VmAiAssistant {

    private fun buildChatModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = content { text(SYSTEM_INSTRUCTION_TEXT) },
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryChatModel by lazy {
        // gemini-4-hydrogen requires LOW (not MINIMAL) to minimize latency without HTTP 400.
        buildChatModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val fallbackChatModel by lazy {
        buildChatModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private val profileSchema = Schema.obj(
        properties = mapOf(
            "name" to Schema.string(description = "Short VM profile name"),
            "cpuCores" to Schema.integer(description = "Safe virtual CPU core count (1-8)"),
            "ramMb" to Schema.integer(description = "Safe RAM allocation in MB (multiple of 512)"),
            "diskSizeGb" to Schema.integer(description = "Sparse QCOW2 virtual disk size in GB (32-256)"),
            "resolution" to Schema.enumeration(
                values = listOf("HD_720P", "HD_PLUS", "FHD_1080P"),
                description = "Recommended guest display resolution"
            ),
            "diskBus" to Schema.enumeration(
                values = listOf("VIRTIO", "NVME"),
                description = "Recommended virtual disk controller bus"
            ),
            "rationale" to Schema.string(description = "Concise 2-sentence explanation tied to device hardware")
        )
    )

    private fun buildProfileModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = content { text(SYSTEM_INSTRUCTION_TEXT) },
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = profileSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryProfileModel by lazy {
        buildProfileModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val fallbackProfileModel by lazy {
        buildProfileModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun streamTroubleshootingReply(
        history: List<Content>,
        userMessage: String,
        hardwareContext: String,
        onPartialText: (String) -> Unit
    ): String {
        val enrichedPrompt = """
            [LIVE DEVICE & VM CONTEXT]
            $hardwareContext

            [USER QUESTION]
            $userMessage
        """.trimIndent()

        return runWithFallback(primaryChatModel, fallbackChatModel) { model ->
            val chat = model.startChat(history = history)
            val buffer = StringBuilder()
            chat.sendMessageStream(enrichedPrompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onPartialText(buffer.toString())
                }
            }
            buffer.toString()
        }
    }

    suspend fun generateRecommendedProfile(
        hardwareContext: String,
        goal: String
    ): RecommendedVmProfile {
        val prompt = """
            Generate an optimal, safe Windows 11 ARM64 QEMU virtual machine profile for this Android device.
            Goal: $goal

            Device & storage telemetry:
            $hardwareContext
        """.trimIndent()

        val rawJson = runWithFallback(primaryProfileModel, fallbackProfileModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (rawJson.isBlank()) {
            throw IllegalStateException("AI returned an empty configuration payload.")
        }

        val obj = JSONObject(rawJson)
        val resolution = runCatching {
            DisplayResolution.valueOf(obj.optString("resolution", "HD_720P"))
        }.getOrDefault(DisplayResolution.HD_720P)
        val diskBus = runCatching {
            DiskBus.valueOf(obj.optString("diskBus", "VIRTIO"))
        }.getOrDefault(DiskBus.VIRTIO)

        return RecommendedVmProfile(
            name = obj.optString("name", "Windows 11 ARM64 Optimal"),
            cpuCores = obj.optInt("cpuCores", 4).coerceIn(1, 8),
            ramMb = obj.optInt("ramMb", 4096).coerceIn(1024, 12288),
            diskSizeGb = obj.optInt("diskSizeGb", 64).coerceIn(32, 256),
            resolution = resolution,
            diskBus = diskBus,
            rationale = obj.optString("rationale", "Balanced for ARM64 Android memory and storage limits.")
        )
    }
}
