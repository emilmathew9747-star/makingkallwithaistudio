package com.jarvis.assistant.network

import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jarvis.assistant.data.model.GeminiConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * xAI Grok Voice Agent WebSocket client (wss://api.x.ai/v1/realtime).
 * Streams 16kHz PCM audio in, receives 24kHz PCM audio out, and supports
 * real-time function calling for execute_kall_command.
 */
class GrokVoiceWebSocket(
    private val apiKey: String,
    private val voiceName: String,
    private val systemPrompt: String,
    private val listener: GeminiLiveWebSocket.Listener
) {
    companion object {
        private const val TAG = "GrokVoiceWebSocket"
    }

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .protocols(listOf(ProtocolHolder.HTTP_1_1))
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private object ProtocolHolder {
        val HTTP_1_1 = okhttp3.Protocol.HTTP_1_1
    }

    @Volatile private var webSocket: WebSocket? = null
    private val isConnected = AtomicBoolean(false)
    private val isManuallyStopped = AtomicBoolean(false)
    private var coroutineScope: CoroutineScope? = null
    private var reconnectJob: Job? = null

    fun connect(scope: CoroutineScope) {
        coroutineScope = scope
        isManuallyStopped.set(false)
        initiateConnection()
    }

    private fun initiateConnection() {
        if (apiKey.isBlank()) {
            listener.onError("Grok API Key is missing. Please configure it in Settings.")
            return
        }
        listener.onConnectionStateChanged("CONNECTING...")
        try {
            val request = Request.Builder()
                .url(GeminiConstants.GROK_WS_URL)
                .addHeader("Authorization", "Bearer $apiKey")
                .build()

            webSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "Connected to Grok Voice Agent")
                    isConnected.set(true)
                    listener.onConnectionStateChanged("LIVE")
                    sendSessionUpdate(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleIncomingMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleIncomingMessage(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    isConnected.set(false)
                    if (!isManuallyStopped.get()) {
                        listener.onConnectionStateChanged("RECONNECTING...")
                        scheduleReconnect()
                    } else {
                        listener.onConnectionStateChanged("OFFLINE")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    isConnected.set(false)
                    val code = response?.code
                    if (code == 401 || code == 403) {
                        isManuallyStopped.set(true)
                        listener.onError("Grok authentication failed (HTTP $code). Check your Grok API key in Settings.")
                        listener.onConnectionStateChanged("OFFLINE")
                    } else if (!isManuallyStopped.get()) {
                        listener.onError("Grok connection lost: ${t.message ?: "Network error"}. Retrying...")
                        listener.onConnectionStateChanged("RECONNECTING...")
                        scheduleReconnect()
                    } else {
                        listener.onConnectionStateChanged("OFFLINE")
                    }
                }
            })
        } catch (e: Exception) {
            listener.onError("Grok connection failed: ${e.message}")
            listener.onConnectionStateChanged("OFFLINE")
        }
    }

    private fun sendSessionUpdate(ws: WebSocket) {
        val sessionUpdate = mapOf(
            "type" to "session.update",
            "session" to mapOf(
                "modalities" to listOf("text", "audio"),
                "instructions" to systemPrompt,
                "voice" to voiceName.lowercase(),
                "turn_detection" to mapOf("type" to "server_vad"),
                "audio" to mapOf(
                    "input" to mapOf(
                        "format" to mapOf("type" to "audio/pcm", "rate" to 16000)
                    ),
                    "output" to mapOf(
                        "format" to mapOf("type" to "audio/pcm", "rate" to 24000)
                    )
                ),
                "tools" to listOf(
                    mapOf(
                        "type" to "function",
                        "name" to "execute_kall_command",
                        "description" to "Execute any Android phone action: open apps/websites, adjust brightness or volume, toggle flashlight, control Wi-Fi/Mobile Data/Bluetooth, lock screen, search/play YouTube, subscribe YouTube channel, read screen, tap UI buttons, scroll, type, or send/call on WhatsApp.",
                        "parameters" to mapOf(
                            "type" to "object",
                            "properties" to mapOf(
                                "command" to mapOf(
                                    "type" to "string",
                                    "description" to "Clean natural language command or user confirmation reply like 'yes' or 'no'."
                                )
                            ),
                            "required" to listOf("command")
                        )
                    )
                )
            )
        )
        ws.send(gson.toJson(sessionUpdate))
    }

    private fun handleIncomingMessage(jsonText: String) {
        try {
            val obj = JsonParser.parseString(jsonText).asJsonObject
            val type = obj.get("type")?.asString ?: return

            when (type) {
                "response.output_audio.delta", "response.audio.delta" -> {
                    val delta = obj.get("delta")?.asString ?: return
                    val pcm = Base64.decode(delta, Base64.DEFAULT)
                    if (pcm.isNotEmpty()) listener.onAudioDataReceived(pcm)
                }
                "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> {
                    val delta = obj.get("delta")?.asString ?: return
                    if (delta.isNotEmpty()) listener.onAssistantTextReceived(delta)
                }
                "input_audio_buffer.speech_started" -> {
                    listener.onInterrupted()
                }
                "response.function_call_arguments.done" -> {
                    val callId = obj.get("call_id")?.asString ?: ""
                    val name = obj.get("name")?.asString ?: "execute_kall_command"
                    val argsRaw = obj.get("arguments")?.asString ?: "{}"
                    val argsMap = mutableMapOf<String, String>()
                    runCatching {
                        val parsed = JsonParser.parseString(argsRaw).asJsonObject
                        for ((k, v) in parsed.entrySet()) {
                            argsMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                        }
                    }
                    listener.onToolCall(callId, name, argsMap)
                }
                "response.done" -> {
                    listener.onTurnCompleted()
                }
                "error" -> {
                    val errMsg = obj.getAsJsonObject("error")?.get("message")?.asString
                        ?: "Grok Realtime error"
                    listener.onError(errMsg)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Grok parse error: ${e.message}")
        }
    }

    fun sendToolResponse(callId: String, resultText: String) {
        if (!isConnected.get()) return
        try {
            val itemCreate = mapOf(
                "type" to "conversation.item.create",
                "item" to mapOf(
                    "type" to "function_call_output",
                    "call_id" to callId,
                    "output" to resultText
                )
            )
            webSocket?.send(gson.toJson(itemCreate))
            webSocket?.send(gson.toJson(mapOf("type" to "response.create")))
        } catch (e: Exception) {
            Log.e(TAG, "Error sending Grok tool response: ${e.message}")
        }
    }

    fun sendAudioChunk(pcm16k: ByteArray) {
        if (!isConnected.get() || pcm16k.isEmpty()) return
        try {
            val payload = mapOf(
                "type" to "input_audio_buffer.append",
                "audio" to Base64.encodeToString(pcm16k, Base64.NO_WRAP)
            )
            webSocket?.send(gson.toJson(payload))
        } catch (e: Exception) {
            Log.e(TAG, "Error sending Grok audio chunk: ${e.message}")
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = coroutineScope?.launch(Dispatchers.IO) {
            delay(2500)
            if (!isManuallyStopped.get()) initiateConnection()
        }
    }

    fun disconnect() {
        isManuallyStopped.set(true)
        reconnectJob?.cancel()
        reconnectJob = null
        isConnected.set(false)
        try {
            webSocket?.close(1000, "Client stopped session")
        } catch (_: Exception) {
        } finally {
            webSocket = null
        }
        listener.onConnectionStateChanged("OFFLINE")
    }
}
