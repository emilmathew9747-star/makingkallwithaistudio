package com.jarvis.assistant.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.audio.AudioPlayer
import com.jarvis.assistant.audio.AudioRecorder
import com.jarvis.assistant.data.model.ConversationState
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.data.repository.ChatRepository
import com.jarvis.assistant.network.GeminiLiveWebSocket
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallTtsManager
import com.jarvis.assistant.util.PromptGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JarvisApp
    private val preferences: AppPreferences = app.preferences
    private val chatRepository: ChatRepository = app.chatRepository
    private var localTts: KallTtsManager? = null

    private val _isSessionOn = MutableStateFlow(false)
    val isSessionOn: StateFlow<Boolean> = _isSessionOn.asStateFlow()

    private val _conversationState = MutableStateFlow(ConversationState.IDLE)
    val conversationState: StateFlow<ConversationState> = _conversationState.asStateFlow()

    private val _isMicMuted = MutableStateFlow(preferences.isMicMuted)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _connectionStatus = MutableStateFlow("READY")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _liveTime = MutableStateFlow("")
    val liveTime: StateFlow<String> = _liveTime.asStateFlow()

    private val _personalityName = MutableStateFlow(preferences.personality)
    val personalityName: StateFlow<String> = _personalityName.asStateFlow()

    private val _eventFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val eventFlow: SharedFlow<String> = _eventFlow.asSharedFlow()

    private var audioRecorder: AudioRecorder? = null
    private var audioPlayer: AudioPlayer? = null
    private var liveWebSocket: GeminiLiveWebSocket? = null
    private var grokWebSocket: com.jarvis.assistant.network.GrokVoiceWebSocket? = null

    private var timeClockJob: Job? = null
    private val currentTurnAssistantText = StringBuilder()
    @Volatile private var lastUserSpeechDetectedTime = 0L

    init {
        startTimeClock()
    }

    private fun startTimeClock() {
        timeClockJob = viewModelScope.launch(Dispatchers.Default) {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            while (isActive) {
                _liveTime.value = sdf.format(Date())
                delay(1000)
            }
        }
    }

    fun refreshSettings() {
        _personalityName.value = preferences.personality
        _isMicMuted.value = preferences.isMicMuted
        audioRecorder?.setMuted(preferences.isMicMuted)
    }

    fun toggleSession() {
        if (_isSessionOn.value) stopSession() else startSession()
    }

    private fun startSession() {
        val isGrok = preferences.aiProvider == com.jarvis.assistant.data.model.GeminiConstants.PROVIDER_GROK
        val apiKey = if (isGrok) preferences.grokApiKey.trim() else preferences.apiKey.trim()
        if (apiKey.isBlank()) {
            _eventFlow.tryEmit(
                if (isGrok) "Please configure your Grok API Key in Settings first."
                else "Please configure your Gemini API Key in Settings first."
            )
            return
        }

        _isSessionOn.value = true
        HandsFreeState.isGeminiLiveSessionActive = true
        _conversationState.value = ConversationState.IDLE
        synchronized(currentTurnAssistantText) { currentTurnAssistantText.clear() }

        // 1. Output player (24kHz mono)
        audioPlayer = AudioPlayer(
            onPlaybackStateChanged = { isPlaying ->
                if (isPlaying) {
                    _conversationState.value = ConversationState.SPEAKING
                } else {
                    finalizeTurn()
                    if (_isSessionOn.value) {
                        _conversationState.value = ConversationState.LISTENING
                    }
                }
            },
            onPlaybackAmplitude = { amp ->
                if (_conversationState.value == ConversationState.SPEAKING) {
                    _audioLevel.value = amp
                }
            }
        ).apply { start() }

        // 2. Gemini Live WebSocket
        val systemPrompt = PromptGenerator.generateSystemPrompt(
            personality = preferences.personality,
            userName = preferences.userName,
            memoryBlock = app.memoryManager.buildPromptMemoryBlock()
        )

        val wsListener = object : GeminiLiveWebSocket.Listener {
            override fun onConnectionStateChanged(status: String) {
                _connectionStatus.value = status
                if (status == "LIVE" && _conversationState.value == ConversationState.IDLE) {
                    _conversationState.value = ConversationState.LISTENING
                }
            }

            override fun onAudioDataReceived(pcmData: ByteArray) {
                _conversationState.value = ConversationState.SPEAKING
                audioPlayer?.enqueueAudio(pcmData)
            }

            override fun onAssistantTextReceived(textChunk: String) {
                synchronized(currentTurnAssistantText) { currentTurnAssistantText.append(textChunk) }
            }

            override fun onToolCall(callId: String, functionName: String, args: Map<String, String>) {
                val cmd = args["command"].orEmpty()
                viewModelScope.launch {
                    HandsFreeState.updateRecognizedSpeech(cmd)
                    val response = app.commandEngine.processCommand(cmd)
                    HandsFreeState.updateActionMessage(response.actionSummary)
                    liveWebSocket?.sendToolResponse(callId, functionName, response.spokenText)
                    grokWebSocket?.sendToolResponse(callId, response.spokenText)
                }
            }

            override fun onInterrupted() {
                audioPlayer?.flush()
                synchronized(currentTurnAssistantText) { currentTurnAssistantText.clear() }
                _conversationState.value = ConversationState.LISTENING
            }

            override fun onTurnCompleted() {}

            override fun onError(message: String) {
                _eventFlow.tryEmit(message)
            }
        }

        if (isGrok) {
            grokWebSocket = com.jarvis.assistant.network.GrokVoiceWebSocket(
                apiKey = apiKey,
                voiceName = preferences.grokVoice,
                systemPrompt = systemPrompt,
                listener = wsListener
            ).apply { connect(viewModelScope) }
        } else {
            liveWebSocket = GeminiLiveWebSocket(
                apiKey = apiKey,
                model = preferences.aiModel,
                voiceName = preferences.voice,
                systemPrompt = systemPrompt,
                listener = wsListener
            ).apply { connect(viewModelScope) }
        }

        // 3. Microphone (16kHz mono, hardware AEC)
        audioRecorder = AudioRecorder { chunk, amplitude ->
            if (_isSessionOn.value) {
                liveWebSocket?.sendAudioChunk(chunk)
                grokWebSocket?.sendAudioChunk(chunk)

                if (amplitude > 0.08f) {
                    lastUserSpeechDetectedTime = System.currentTimeMillis()
                    if (_conversationState.value != ConversationState.SPEAKING) {
                        _conversationState.value = ConversationState.LISTENING
                        _audioLevel.value = amplitude
                    }
                } else if (_conversationState.value == ConversationState.LISTENING) {
                    _audioLevel.value = amplitude
                    val silentDuration = System.currentTimeMillis() - lastUserSpeechDetectedTime
                    if (silentDuration > 700 && lastUserSpeechDetectedTime > 0) {
                        _conversationState.value = ConversationState.THINKING
                    }
                }
            }
        }.apply {
            setMuted(preferences.isMicMuted)
            if (!start(viewModelScope)) {
                _eventFlow.tryEmit("Unable to start the microphone.")
            }
        }
    }

    private fun finalizeTurn() {
        val reply = synchronized(currentTurnAssistantText) {
            val s = currentTurnAssistantText.toString().trim()
            currentTurnAssistantText.clear()
            s
        }
        // Native-audio models may return no text; still record the turn.
        chatRepository.addTurn(
            userText = "Spoken user query",
            jarvisText = reply
        )
    }

    private fun stopSession() {
        _isSessionOn.value = false
        HandsFreeState.isGeminiLiveSessionActive = false

        audioRecorder?.stop()
        audioRecorder = null

        audioPlayer?.flush()
        audioPlayer?.release()
        audioPlayer = null

        liveWebSocket?.disconnect()
        liveWebSocket = null

        grokWebSocket?.disconnect()
        grokWebSocket = null

        synchronized(currentTurnAssistantText) { currentTurnAssistantText.clear() }
        lastUserSpeechDetectedTime = 0L
        _conversationState.value = ConversationState.IDLE
        _connectionStatus.value = "READY"
        _audioLevel.value = 0f
    }

    fun toggleMicMute() {
        val newMuted = !_isMicMuted.value
        _isMicMuted.value = newMuted
        preferences.isMicMuted = newMuted
        audioRecorder?.setMuted(newMuted)
        _eventFlow.tryEmit(if (newMuted) "Microphone Muted" else "Microphone Unmuted")
    }

    fun executeTextCommand(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            HandsFreeState.updateRecognizedSpeech(text)
            val response = app.commandEngine.processCommand(text)
            HandsFreeState.updateActionMessage(response.actionSummary)
            chatRepository.addTurn(text, response.spokenText)
            _eventFlow.tryEmit(response.spokenText)
            if (localTts == null) {
                localTts = KallTtsManager(app, preferences)
            }
            localTts?.speak(response.spokenText)
        }
    }

    fun stopSessionIfActive() {
        if (_isSessionOn.value) stopSession()
    }

    override fun onCleared() {
        super.onCleared()
        timeClockJob?.cancel()
        localTts?.shutdown()
        stopSession()
    }
}
