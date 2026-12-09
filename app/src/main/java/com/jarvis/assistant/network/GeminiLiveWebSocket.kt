package com.jarvis.assistant.network

import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jarvis.assistant.data.model.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class GeminiLiveWebSocket(
    private val apiKey: String,
    private val model: String,
    private val voiceName: String,
    private val systemPrompt: String,
    private val listener: Listener
) {
    interface Listener {
        fun onConnectionStateChanged(status: String)
        fun onAudioDataReceived(pcmData: ByteArray)
        fun onAssistantTextReceived(textChunk: String)
        fun onToolCall(callId: String, functionName: String, args: Map<String, String>)
        fun onInterrupted()
        fun onTurnCompleted()
        fun onError(message: String)
    }

    companion object {
        private const val TAG = "GeminiLiveWebSocket"
    }

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(GeminiConstants.KEEPALIVE_INTERVAL_SEC, TimeUnit.SECONDS) // RFC 6455 ping frames only
        .retryOnConnectionFailure(true)
        .build()

    @Volatile private var webSocket: WebSocket? = null
    private val isConnected = AtomicBoolean(false)
    private val isManuallyStopped = AtomicBoolean(false)
    private var coroutineScope: CoroutineScope? = null

    private var sessionRenewalJob: Job? = null
    private var reconnectJob: Job? = null

    fun connect(scope: CoroutineScope) {
        coroutineScope = scope
        isManuallyStopped.set(false)
        initiateConnection()
    }

    private fun initiateConnection() {
        if (apiKey.isBlank()) {
            listener.onError("Gemini API Key is missing. Please configure it in Settings.")
            return
        }

        listener.onConnectionStateChanged("CONNECTING...")

        try {
            val url = "${GeminiConstants.WS_BASE_URL}?key=$apiKey"
            val request = Request.Builder().url(url).build()

            webSocket = client.newWebSocket(request, object : WebSocketListener() {
                private fun isStale(ws: WebSocket): Boolean {
                    val current = this@GeminiLiveWebSocket.webSocket
                    return current != null && current !== ws
                }

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "WebSocket connected to Gemini Live")
                    isConnected.set(true)
                    listener.onConnectionStateChanged("LIVE")
                    sendSetupMessage(webSocket)
                    startSessionRenewal()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleIncomingMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleIncomingMessage(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "WebSocket closing: $code / $reason")
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "WebSocket closed: $code / $reason")
                    if (isStale(webSocket)) return // old socket replaced during renewal
                    isConnected.set(false)
                    stopTimers()
                    if (code == 1008) {
                        // Invalid API key or model: abort, never auto-reconnect
                        isManuallyStopped.set(true)
                        listener.onError("Model not supported or invalid API key ($reason). Check your key in Settings.")
                        listener.onConnectionStateChanged("OFFLINE")
                    } else if (!isManuallyStopped.get()) {
                        listener.onConnectionStateChanged("RECONNECTING...")
                        scheduleReconnect()
                    } else {
                        listener.onConnectionStateChanged("OFFLINE")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val errorMsg = t.message ?: "WebSocket connection failure"
                    Log.e(TAG, "WebSocket failure: $errorMsg", t)
                    if (isStale(webSocket)) return
                    isConnected.set(false)
                    stopTimers()
                    if (response?.code == 400 || response?.code == 401 || response?.code == 403) {
                        isManuallyStopped.set(true)
                        listener.onError("Authentication failed (HTTP ${response.code}). Check your API key in Settings.")
                        listener.onConnectionStateChanged("OFFLINE")
                    } else if (!isManuallyStopped.get()) {
                        listener.onError("Connection lost: $errorMsg. Retrying...")
                        listener.onConnectionStateChanged("RECONNECTING...")
                        scheduleReconnect()
                    } else {
                        listener.onConnectionStateChanged("OFFLINE")
                    }
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Error initiating WebSocket connection: ${e.message}", e)
            listener.onError("Connection failed: ${e.message}")
            listener.onConnectionStateChanged("OFFLINE")
        }
    }

    private fun sendSetupMessage(ws: WebSocket) {
        val setupPayload = SetupPayload(
            model = model,
            generationConfig = GenerationConfigPayload(
                responseModalities = listOf("AUDIO"),
                speechConfig = SpeechConfigPayload(
                    voiceConfig = VoiceConfigPayload(
                        prebuiltVoiceConfig = PrebuiltVoiceConfigPayload(voiceName = voiceName)
                    )
                )
            ),
            systemInstruction = ContentPayload(
                parts = listOf(PartTextPayload(text = systemPrompt))
            ),
            tools = listOf(
                ToolPayload(
                    functionDeclarations = listOf(
                        FunctionDeclarationPayload(
                            name = "execute_kall_command",
                            description = "Execute any Android phone action: open installed apps (e.g. Google Play Store, YouTube, WhatsApp, Camera, Settings), adjust brightness or volume, toggle flashlight, check battery/network/Bluetooth/Wi-Fi, lock phone, search or play YouTube videos, control media playback, send or call on WhatsApp, set alarms/timers, search web, or save/recall memory.",
                            parameters = FunctionParametersPayload(
                                properties = mapOf(
                                    "command" to PropertySchemaPayload(
                                        type = "STRING",
                                        description = "Clear natural language command, e.g. 'open Google Play Store', 'set brightness to 80 percent', 'send WhatsApp message to Rahul saying hi', 'play Believer on YouTube'."
                                    )
                                ),
                                required = listOf("command")
                            )
                        )
                    )
                )
            )
        )
        val json = gson.toJson(GeminiBidiSetup(setup = setupPayload))
        Log.d(TAG, "Sending BidiSetup payload to Gemini Live")
        ws.send(json)
    }

    private fun handleIncomingMessage(jsonText: String) {
        try {
            val jsonObject = JsonParser.parseString(jsonText).asJsonObject

            if (jsonObject.has("toolCall")) {
                val toolCall = jsonObject.getAsJsonObject("toolCall")
                val calls = toolCall.getAsJsonArray("functionCalls")
                if (calls != null) {
                    for (i in 0 until calls.size()) {
                        val call = calls.get(i).asJsonObject
                        val callId = call.get("id")?.asString ?: ""
                        val name = call.get("name")?.asString ?: ""
                        val argsMap = mutableMapOf<String, String>()
                        if (call.has("args") && call.get("args").isJsonObject) {
                            val argsObj = call.getAsJsonObject("args")
                            for ((k, v) in argsObj.entrySet()) {
                                argsMap[k] = if (v.isJsonPrimitive) v.asString else v.toString()
                            }
                        }
                        listener.onToolCall(callId, name, argsMap)
                    }
                }
            }

            if (!jsonObject.has("serverContent")) return
            val serverContent = jsonObject.getAsJsonObject("serverContent")

            if (serverContent.has("interrupted") && serverContent.get("interrupted").asBoolean) {
                Log.d(TAG, "Server signaled turn interrupted")
                listener.onInterrupted()
            }

            if (serverContent.has("modelTurn")) {
                val modelTurn = serverContent.getAsJsonObject("modelTurn")
                if (modelTurn.has("parts")) {
                    val parts = modelTurn.getAsJsonArray("parts")
                    for (i in 0 until parts.size()) {
                        val part = parts.get(i).asJsonObject

                        if (part.has("text")) {
                            val text = part.get("text").asString
                            if (!text.isNullOrBlank()) listener.onAssistantTextReceived(text)
                        }

                        if (part.has("inlineData")) {
                            val inlineData = part.getAsJsonObject("inlineData")
                            if (inlineData.has("data")) {
                                val pcmBytes = Base64.decode(inlineData.get("data").asString, Base64.DEFAULT)
                                listener.onAudioDataReceived(pcmBytes)
                            }
                        }
                    }
                }
            }

            if (serverContent.has("turnComplete") && serverContent.get("turnComplete").asBoolean) {
                Log.d(TAG, "Server signaled turnComplete")
                listener.onTurnCompleted()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing incoming server JSON: ${e.message}", e)
        }
    }

    fun sendToolResponse(callId: String, functionName: String, resultText: String) {
        if (!isConnected.get()) return
        try {
            val payload = GeminiToolResponse(
                toolResponse = ToolResponsePayload(
                    functionResponses = listOf(
                        FunctionResponseItem(
                            id = callId,
                            name = functionName,
                            response = mapOf("result" to resultText)
                        )
                    )
                )
            )
            webSocket?.send(gson.toJson(payload))
        } catch (e: Exception) {
            Log.e(TAG, "Error sending tool response: ${e.message}")
        }
    }

    fun sendAudioChunk(pcm16k: ByteArray) {
        if (!isConnected.get() || pcm16k.isEmpty()) return
        try {
            val realtimeInput = GeminiRealtimeInput(
                realtimeInput = RealtimeAudioInput(
                    audio = RealtimeAudioPayload(
                        mimeType = "audio/pcm;rate=16000",
                        data = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
                    )
                )
            )
            webSocket?.send(gson.toJson(realtimeInput))
        } catch (e: Exception) {
            Log.e(TAG, "Error sending audio chunk: ${e.message}")
        }
    }

    private fun startSessionRenewal() {
        sessionRenewalJob?.cancel()
        sessionRenewalJob = coroutineScope?.launch(Dispatchers.IO) {
            delay(GeminiConstants.SESSION_RENEWAL_MS)
            if (isActive && !isManuallyStopped.get()) {
                Log.d(TAG, "9-minute session threshold reached. Renewing session...")
                val old = webSocket
                initiateConnection() // reassigns webSocket first so old socket callbacks are ignored
                old?.close(1000, "Session renewal")
            }
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = coroutineScope?.launch(Dispatchers.IO) {
            delay(3000)
            if (!isManuallyStopped.get()) {
                Log.d(TAG, "Attempting auto-reconnect...")
                initiateConnection()
            }
        }
    }

    private fun stopTimers() {
        sessionRenewalJob?.cancel()
        sessionRenewalJob = null
    }

    fun disconnect() {
        isManuallyStopped.set(true)
        stopTimers()
        reconnectJob?.cancel()
        reconnectJob = null
        isConnected.set(false)

        try {
            webSocket?.close(1000, "Client stopped session")
        } catch (e: Exception) {
            Log.e(TAG, "Error closing webSocket: ${e.message}")
        } finally {
            webSocket = null
        }
        listener.onConnectionStateChanged("OFFLINE")
    }
}
