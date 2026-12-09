package com.jarvis.assistant.command

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import com.jarvis.assistant.automation.DeviceControlManager
import com.jarvis.assistant.automation.WhatsAppManager
import com.jarvis.assistant.automation.YouTubeAutomationManager
import com.jarvis.assistant.data.preferences.AppPreferences
import com.jarvis.assistant.memory.MemoryCategory
import com.jarvis.assistant.memory.MemoryManager
import com.jarvis.assistant.memory.ShortTermMemoryManager
import com.jarvis.assistant.network.GeminiRestClient
import com.jarvis.assistant.service.HandsFreeState
import com.jarvis.assistant.service.KallNotificationListenerService
import com.jarvis.assistant.service.UiCommandEvent
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class CommandResponse(
    val spokenText: String,
    val actionSummary: String,
    val shouldStopHandsFree: Boolean = false,
    val shouldPauseHandsFree: Boolean = false,
    val keepListeningForConfirmation: Boolean = false
)

/**
 * Central Natural-Language Command Engine for KALL.
 * Performs intent classification, entity extraction, short-term context resolution,
 * confirmation handling, and dispatches to DeviceControl, YouTube, WhatsApp, Memory, or Gemini Q&A.
 */
class CommandEngine(
    private val context: Context,
    private val preferences: AppPreferences,
    val memoryManager: MemoryManager,
    val youTubeManager: YouTubeAutomationManager,
    val deviceControl: DeviceControlManager,
    val whatsAppManager: WhatsAppManager,
    private val geminiRestClient: GeminiRestClient
) {

    suspend fun processCommand(rawInput: String): CommandResponse {
        val cleaned = stripWakeWordPrefix(rawInput.trim())
        if (cleaned.isEmpty()) {
            return CommandResponse(
                spokenText = "Yes boss, KALL systems are online. How can I assist you?",
                actionSummary = "Wake word acknowledged"
            )
        }

        val lower = cleaned.lowercase(Locale.getDefault())

        // 1. Handle any pending confirmation first
        val pending = memoryManager.shortTerm.pendingConfirmation
        if (pending != null) {
            return handlePendingConfirmation(pending, cleaned, lower)
        }

        // 2. Hands-free lifecycle commands
        if (lower.contains("go to sleep") || lower.contains("stop listening") || lower.contains("disable hands free") || lower.contains("disable hands-free")) {
            return CommandResponse(
                spokenText = "Going to sleep, boss. Say Hey Kall or toggle Hands-Free Mode when you need me.",
                actionSummary = "Stopping Hands-Free Mode",
                shouldStopHandsFree = true
            )
        }
        if (lower.contains("pause listening")) {
            return CommandResponse(
                spokenText = "Pausing listening, boss.",
                actionSummary = "Paused Hands-Free Mode",
                shouldPauseHandsFree = true
            )
        }
        if (lower.contains("activate hands-free") || lower.contains("activate hands free") || lower.contains("start hands free")) {
            return CommandResponse(
                spokenText = "Hands-Free Mode is active, boss.",
                actionSummary = "Hands-Free Mode active"
            )
        }

        // 3. Memory commands
        if (lower.startsWith("remember that ") || lower.startsWith("save that ") || lower.startsWith("my favourite song is ") || lower.startsWith("my favorite song is ")) {
            return handleRememberCommand(cleaned, lower)
        }
        if (lower.contains("what do you remember") || lower.contains("what is my favourite song") || lower.contains("what is my favorite song")) {
            return handleRecallMemory(lower)
        }

        // 4. WhatsApp / messaging commands (handles "whatsapp" OR "send/sent message to X ..." / "message X ...")
        if (lower.contains("whatsapp") ||
            lower.startsWith("send a message to ") ||
            lower.startsWith("send message to ") ||
            lower.startsWith("sent a message to ") ||
            lower.startsWith("sent message to ") ||
            lower.startsWith("message ")
        ) {
            return handleWhatsAppCommand(cleaned, lower)
        }

        // 4b. Screen & Touch UI Automation + YouTube Subscribe + Browser Sites
        tryUiAndBrowserCommand(cleaned, lower)?.let { return it }

        // 5. YouTube & Media playback commands
        if (isMediaControlCommand(lower)) {
            return handleMediaControl(lower)
        }
        if (isYouTubeOrPlayCommand(lower)) {
            return handleYouTubeCommand(cleaned, lower)
        }

        // 6. Device Controls (Volume, Brightness, Flashlight, Bluetooth, Wi-Fi, Airplane, Lock, Battery, Apps)
        tryDeviceControl(cleaned, lower)?.let { return it }

        // 7. Additional Assistant Features (Time, Date, Alarm, Timer, Notifications, Web Search)
        tryAdditionalFeature(cleaned, lower)?.let { return it }

        // 8. General AI Question Answering via Gemini
        val aiResult = geminiRestClient.askQuestion(cleaned)
        return aiResult.fold(
            onSuccess = { reply ->
                memoryManager.shortTerm.addTurn(cleaned, reply)
                CommandResponse(reply, "Answered via Gemini AI")
            },
            onFailure = { err ->
                CommandResponse(err.message ?: "Unable to answer right now.", "AI request failed")
            }
        )
    }

    private fun handlePendingConfirmation(
        pending: ShortTermMemoryManager.PendingConfirmation,
        raw: String,
        lower: String
    ): CommandResponse {
        val norm = lower.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val isYes = listOf(
            "yes", "yeah", "yep", "yup", "confirm", "send it", "send", "do it",
            "okay", "ok", "sure", "go ahead", "proceed", "please send", "haan", "bhej do"
        ).any { norm == it || norm.startsWith("$it ") || norm.contains(" $it") }
        val isNo = listOf("no", "nope", "cancel", "stop", "dont", "do not", "mat bhejo", "nahi")
            .any { norm == it || norm.startsWith("$it ") }

        when (pending) {
            is ShortTermMemoryManager.PendingConfirmation.SendWhatsAppMessage -> {
                if (isYes) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    val res = whatsAppManager.openChatWithMessage(pending.phoneNumber, pending.message)
                    return CommandResponse(res.message, "WhatsApp message prepared for ${pending.contactName}")
                } else if (isNo) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    return CommandResponse("Okay boss, cancelled sending the WhatsApp message.", "WhatsApp send cancelled")
                }
                return CommandResponse(
                    "Boss, should I send this WhatsApp message to ${pending.contactName}? Say yes to open WhatsApp or no to cancel.",
                    "Awaiting WhatsApp confirmation",
                    keepListeningForConfirmation = true
                )
            }

            is ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact -> {
                if (isNo) {
                    memoryManager.shortTerm.pendingConfirmation = null
                    return CommandResponse("Cancelled WhatsApp action.", "Cancelled")
                }
                val chosen = matchCandidateByReply(pending.candidates, raw, lower)
                if (chosen == null) {
                    return CommandResponse(
                        "Please say the number or full name of the contact, or say cancel.",
                        "Awaiting contact choice",
                        keepListeningForConfirmation = true
                    )
                }
                memoryManager.shortTerm.pendingConfirmation = null
                memoryManager.shortTerm.lastContactName = chosen.first
                return if (pending.isCall) {
                    val res = whatsAppManager.initiateWhatsAppCall(chosen.first, chosen.second, pending.isVideoCall)
                    CommandResponse(res.message, "WhatsApp call -> ${chosen.first}")
                } else if (!pending.message.isNullOrBlank()) {
                    askWhatsAppSendConfirmation(chosen.first, chosen.second, pending.message)
                } else {
                    val res = whatsAppManager.openChatWithMessage(chosen.second, null)
                    CommandResponse(res.message, "Opened WhatsApp chat with ${chosen.first}")
                }
            }

            is ShortTermMemoryManager.PendingConfirmation.SavePersonalMemory -> {
                memoryManager.shortTerm.pendingConfirmation = null
                return if (isYes) {
                    val res = memoryManager.saveMemory(pending.key, pending.value, pending.category, encrypt = true)
                    res.fold(
                        onSuccess = { CommandResponse("Saved securely to memory, boss.", "Saved memory: ${pending.key}") },
                        onFailure = { CommandResponse(it.message ?: "Could not save memory.", "Memory save blocked") }
                    )
                } else {
                    CommandResponse("Okay, I will not save that information.", "Memory save declined")
                }
            }
        }
    }

    private fun matchCandidateByReply(
        candidates: List<Pair<String, String>>,
        raw: String,
        lower: String
    ): Pair<String, String>? {
        val indexWords = mapOf("1" to 0, "one" to 0, "first" to 0, "2" to 1, "two" to 1, "second" to 1, "3" to 2, "three" to 2, "third" to 2)
        indexWords.forEach { (word, idx) ->
            if ((lower == word || lower.contains(word)) && idx < candidates.size) {
                return candidates[idx]
            }
        }
        return candidates.firstOrNull { (name, _) ->
            name.lowercase().contains(lower) || lower.contains(name.lowercase())
        }
    }

    private fun handleRememberCommand(raw: String, lower: String): CommandResponse {
        if (!preferences.isMemoryEnabled) {
            return CommandResponse("Memory is currently disabled in Settings.", "Memory disabled")
        }
        if (memoryManager.isSensitiveSecret(raw)) {
            return CommandResponse("For your security, I never store passwords, PINs, or authentication secrets.", "Blocked secret storage")
        }
        if (lower.startsWith("my favourite song is ") || lower.startsWith("my favorite song is ")) {
            val song = raw.substringAfter("song is ", "").trim()
            if (song.isNotEmpty()) {
                memoryManager.saveMemory("favourite_song", song, MemoryCategory.FAVOURITE_SONG, encrypt = false)
                return CommandResponse("Got it, I'll remember $song as your favourite song.", "Saved favourite song")
            }
        }
        val fact = raw.removePrefix("remember that ").removePrefix("Remember that ")
            .removePrefix("save that ").removePrefix("Save that ").trim()
        memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.SavePersonalMemory(
            key = "note_${System.currentTimeMillis() / 1000}",
            value = fact,
            category = MemoryCategory.PERSONAL_FACT
        )
        return CommandResponse(
            "Should I save \"$fact\" to your encrypted long-term memory? Say yes to confirm.",
            "Awaiting memory save permission",
            keepListeningForConfirmation = true
        )
    }

    private fun handleRecallMemory(lower: String): CommandResponse {
        if (!preferences.isMemoryEnabled) {
            return CommandResponse("Memory is disabled in Settings.", "Memory disabled")
        }
        if (lower.contains("favourite song") || lower.contains("favorite song")) {
            val song = memoryManager.getFavouriteSong()
            return if (song != null) {
                CommandResponse("Your favourite song is $song.", "Recalled favourite song")
            } else {
                CommandResponse("You haven't told me your favourite song yet.", "No favourite song saved")
            }
        }
        val all = memoryManager.getAllMemories()
        return if (all.isEmpty()) {
            CommandResponse("Your long-term memory is currently empty.", "Memory empty")
        } else {
            val summary = all.take(4).joinToString(". ") { "${it.category.label}: ${it.value}" }
            CommandResponse("Here is what I remember: $summary.", "Recalled ${all.size} memories")
        }
    }

    private fun handleWhatsAppCommand(raw: String, lower: String): CommandResponse {
        if (lower == "open whatsapp" || lower == "launch whatsapp") {
            val res = whatsAppManager.openWhatsAppApp()
            return CommandResponse(res.message, "Open WhatsApp")
        }

        if (!whatsAppManager.hasContactsPermission()) {
            HandsFreeState.emitUiEvent(
                UiCommandEvent.RequestRuntimePermission(
                    Manifest.permission.READ_CONTACTS,
                    "Contacts permission is needed to find WhatsApp recipients."
                )
            )
            return CommandResponse(
                "I need Contacts permission to find your WhatsApp contact. Please grant the permission prompt.",
                "Contacts permission required"
            )
        }

        // Video or voice call
        if (lower.contains("call")) {
            val isVideo = lower.contains("video")
            val contactQuery = extractContactForCall(raw)
            if (contactQuery.isBlank()) {
                return CommandResponse("Who would you like to call on WhatsApp?", "Missing contact name")
            }
            val matches = whatsAppManager.findContactsByName(contactQuery)
            return when {
                matches.isEmpty() -> CommandResponse("I couldn't find $contactQuery in your contacts.", "Contact not found")
                matches.size == 1 -> {
                    val c = matches.first()
                    memoryManager.shortTerm.lastContactName = c.displayName
                    val res = whatsAppManager.initiateWhatsAppCall(c.displayName, c.phoneNumber, isVideo)
                    CommandResponse(res.message, "WhatsApp ${if (isVideo) "video" else "voice"} call -> ${c.displayName}")
                }
                else -> {
                    val top = matches.take(3).map { it.displayName to it.phoneNumber }
                    val names = top.mapIndexed { i, p -> "${i + 1}: ${p.first}" }.joinToString(", ")
                    memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact(
                        candidates = top,
                        message = null,
                        isCall = true,
                        isVideoCall = isVideo
                    )
                    CommandResponse(
                        "I found multiple contacts: $names. Which one should I call?",
                        "Multiple contacts found",
                        keepListeningForConfirmation = true
                    )
                }
            }
        }

        // Send / draft message: "send a whatsapp message to Rahul saying I will reach in 10 minutes" or "send message to Rahul hi"
        val toIdx = lower.indexOf(" to ")
        val afterTarget = if (toIdx != -1) {
            raw.substring(toIdx + 4).trim()
        } else if (lower.startsWith("message ")) {
            raw.substring(8).trim()
        } else {
            ""
        }
        if (afterTarget.isNotEmpty()) {
            val sayingMatch = Regex("(?i)\\s+(saying|that|message)\\s+").find(afterTarget)
            val contactName: String
            val messageText: String?
            if (sayingMatch != null) {
                contactName = afterTarget.substring(0, sayingMatch.range.first).trim()
                messageText = afterTarget.substring(sayingMatch.range.last + 1).trim()
            } else {
                // Smart split if user says "message Rahul hi how are you" -> first word as contact if >1 word
                val parts = afterTarget.split(Regex("\\s+"), limit = 2)
                val fullMatches = whatsAppManager.findContactsByName(afterTarget)
                if (fullMatches.isNotEmpty() || parts.size == 1) {
                    contactName = afterTarget
                    messageText = null
                } else {
                    contactName = parts[0]
                    messageText = parts[1]
                }
            }

            val matches = whatsAppManager.findContactsByName(contactName)
            return when {
                matches.isEmpty() -> CommandResponse("I couldn't find $contactName in your contacts.", "Contact not found")
                matches.size == 1 -> {
                    val c = matches.first()
                    memoryManager.shortTerm.lastContactName = c.displayName
                    if (messageText.isNullOrBlank()) {
                        val res = whatsAppManager.openChatWithMessage(c.phoneNumber, null)
                        CommandResponse(res.message, "Opened WhatsApp chat with ${c.displayName}")
                    } else {
                        askWhatsAppSendConfirmation(c.displayName, c.phoneNumber, messageText)
                    }
                }
                else -> {
                    val top = matches.take(3).map { it.displayName to it.phoneNumber }
                    val names = top.mapIndexed { i, p -> "${i + 1}: ${p.first}" }.joinToString(", ")
                    memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.ChooseWhatsAppContact(
                        candidates = top,
                        message = messageText,
                        isCall = false,
                        isVideoCall = false
                    )
                    CommandResponse(
                        "I found multiple contacts: $names. Which one do you mean?",
                        "Multiple contacts found",
                        keepListeningForConfirmation = true
                    )
                }
            }
        }

        if (lower.contains("share ")) {
            val text = raw.substringAfter("share ", "").replace("on whatsapp", "", ignoreCase = true).trim()
            val res = whatsAppManager.shareTextViaWhatsApp(text)
            return CommandResponse(res.message, "WhatsApp share")
        }

        val res = whatsAppManager.openWhatsAppApp()
        return CommandResponse(res.message, "Open WhatsApp")
    }

    private fun askWhatsAppSendConfirmation(name: String, phone: String, message: String): CommandResponse {
        if (!preferences.isWhatsAppConfirmRequired) {
            val res = whatsAppManager.openChatWithMessage(phone, message)
            return CommandResponse(res.message, "WhatsApp message -> $name")
        }
        memoryManager.shortTerm.pendingConfirmation = ShortTermMemoryManager.PendingConfirmation.SendWhatsAppMessage(
            contactName = name,
            phoneNumber = phone,
            message = message
        )
        return CommandResponse(
            spokenText = "I drafted a message to $name: \"$message\". Boss, should I send this message?",
            actionSummary = "Drafted WhatsApp message to $name",
            keepListeningForConfirmation = true
        )
    }

    private fun extractContactForCall(raw: String): String {
        return raw.replace(Regex("(?i)(whatsapp|video|voice|audio|call|open|a|with|on|to)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun isMediaControlCommand(lower: String): Boolean {
        return lower == "pause" || lower == "pause music" || lower == "pause youtube" ||
            lower == "resume" || lower == "resume music" || lower == "resume youtube" ||
            lower.contains("next song") || lower.contains("next track") ||
            lower.contains("previous song") || lower.contains("previous track") ||
            lower == "stop youtube" || lower == "stop music"
    }

    private fun handleMediaControl(lower: String): CommandResponse {
        val (keyCode, msg) = when {
            lower.contains("pause") -> KeyEvent.KEYCODE_MEDIA_PAUSE to "Sent pause media command."
            lower.contains("resume") -> KeyEvent.KEYCODE_MEDIA_PLAY to "Sent resume media command."
            lower.contains("next") -> KeyEvent.KEYCODE_MEDIA_NEXT to "Skipped to next track."
            lower.contains("previous") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Returned to previous track."
            else -> KeyEvent.KEYCODE_MEDIA_STOP to "Sent stop media command."
        }
        val ok = youTubeManager.sendMediaControl(keyCode)
        return CommandResponse(
            spokenText = if (ok) msg else "Could not send media control.",
            actionSummary = msg
        )
    }

    private fun isYouTubeOrPlayCommand(lower: String): Boolean {
        return lower.startsWith("play ") ||
            lower.contains("on youtube") ||
            (lower.contains("youtube") && (lower.contains("open") || lower.contains("search") || lower.contains("play"))) ||
            lower.startsWith("search for ") && !lower.contains("google") && !lower.contains("web")
    }

    private suspend fun handleYouTubeCommand(raw: String, lower: String): CommandResponse {
        // "play this youtube video"
        if (lower.contains("play this youtube video") || lower == "play this video") {
            val selected = youTubeManager.selectedVideo
            return if (selected != null) {
                youTubeManager.openVideo(selected.videoId)
                CommandResponse("Playing ${selected.title} on YouTube.", "Playing ${selected.title}")
            } else {
                CommandResponse("No YouTube video is currently selected.", "No selected video")
            }
        }

        // "play my favourite song"
        if (lower.contains("favourite song") || lower.contains("favorite song")) {
            val fav = memoryManager.getFavouriteSong()
                ?: return CommandResponse("You haven't saved a favourite song yet. Say 'my favourite song is ...'", "No favourite song")
            return searchAndPlayYouTube(fav, autoPlay = true)
        }

        // Short-term memory follow-up: "play another one" / "play another song"
        if (lower.contains("another one") || lower.contains("another song")) {
            val lastTopic = memoryManager.shortTerm.lastArtistOrTopic
            if (!lastTopic.isNullOrBlank()) {
                val results = youTubeManager.lastSearchResults
                val nextVid = if (results.size > 1) results[1] else null
                if (nextVid != null) {
                    youTubeManager.selectedVideo = nextVid
                    youTubeManager.openVideo(nextVid.videoId)
                    return CommandResponse("Playing another song: ${nextVid.title}.", "Playing ${nextVid.title}")
                }
                return searchAndPlayYouTube("$lastTopic song", autoPlay = true)
            }
        }

        // --- Smart query extraction ---
        // Strip wake words, "open/opening youtube and search for ...", "search in youtube for ...", etc.
        var query = raw.trim()
            .replace(Regex("(?i)^(hey|ok|okay)\\s+(kall|call|karl|kal|carl|kaal|kell)[,!.;:\\s]*"), "")
            .replace(Regex("(?i)^(open|opening|launch|launching|go\\s+to|start)\\s+(the\\s+)?youtube(\\s+app)?(\\s*(,|and|to|then)\\s*)?"), "")
            .replace(Regex("(?i)^(search|searching|find|finding|look\\s+up)\\s+((on|in)\\s+youtube\\s+)?(for|about)?\\s*"), "")
            .replace(Regex("(?i)^youtube\\s+(search\\s+for|search|play)\\s+"), "")
            .replace(Regex("(?i)^(play|playing)\\s+"), "")
            .replace(Regex("(?i)\\s+(on|in|from)\\s+(the\\s+)?youtube\\s*$"), "")
            .replace(Regex("(?i)^youtube\\s*$"), "")
            .trim()

        // Second pass in case "search for" remained after "open youtube and"
        query = query
            .replace(Regex("(?i)^(search\\s+for|search|play)\\s+"), "")
            .replace(Regex("(?i)\\s+(on|in)\\s+youtube\\s*$"), "")
            .trim()

        val isSearchOnly = lower.contains("search") && !lower.contains("play ")

        // If the query is empty after extraction, the user just said "open youtube"
        if (query.isEmpty() || query.equals("youtube", ignoreCase = true)) {
            deviceControl.launchAppByName("youtube")
            return CommandResponse("Opening YouTube.", "Opened YouTube")
        }

        // Track artist/topic in short-term memory
        val artistMatch = Regex("(?i).*\\bby\\s+(.+)").find(query)
        memoryManager.shortTerm.lastArtistOrTopic = artistMatch?.groupValues?.get(1)?.trim() ?: query
        memoryManager.shortTerm.lastYouTubeQuery = query
        memoryManager.recordUsageIfConsented("last_youtube_topic", query, MemoryCategory.FREQUENT_COMMAND)

        return searchAndPlayYouTube(query, autoPlay = !isSearchOnly)
    }

    private suspend fun searchAndPlayYouTube(query: String, autoPlay: Boolean): CommandResponse {
        val result = youTubeManager.searchVideos(query)
        return result.fold(
            onSuccess = { videos ->
                if (videos.isEmpty()) {
                    CommandResponse("I couldn't find YouTube results for $query.", "No YouTube results")
                } else if (autoPlay) {
                    val top = videos.first()
                    youTubeManager.selectedVideo = top
                    memoryManager.shortTerm.lastSelectedVideoId = top.videoId
                    memoryManager.shortTerm.lastSelectedVideoTitle = top.title
                    val opened = youTubeManager.openVideo(top.videoId)
                    if (opened) {
                        CommandResponse("Playing ${top.title} on YouTube.", "Playing ${top.title}")
                    } else {
                        CommandResponse("Found ${top.title}, but couldn't launch YouTube.", "Launch failed")
                    }
                } else {
                    HandsFreeState.emitUiEvent(UiCommandEvent.ShowYouTubeResults(query))
                    CommandResponse(
                        "I found ${videos.size} YouTube results for $query. Showing them on screen.",
                        "YouTube search: $query"
                    )
                }
            },
            onFailure = { err ->
                // If YouTube API key is missing, tell user clearly (and offer fallback search)
                val msg = err.message ?: "YouTube search failed."
                if (msg.contains("not configured", ignoreCase = true)) {
                    youTubeManager.openYouTubeSearchFallback(query)
                    CommandResponse(
                        "YouTube API key is not configured in Settings, so I opened YouTube search in the app for $query.",
                        "Opened YouTube search fallback"
                    )
                } else {
                    CommandResponse(msg, "YouTube API error")
                }
            }
        )
    }

    private suspend fun tryDeviceControl(raw: String, lower: String): CommandResponse? {
        // Volume
        if (lower.contains("volume") || lower.contains("louder") || lower.contains("quieter") || lower == "mute" || lower == "unmute") {
            val stream = when {
                lower.contains("ring") -> AudioManager.STREAM_RING
                lower.contains("alarm") -> AudioManager.STREAM_ALARM
                else -> AudioManager.STREAM_MUSIC
            }
            val pct = extractPercentage(lower)
            val res = when {
                pct != null -> deviceControl.setVolumePercent(pct, stream)
                lower.contains("unmute") -> deviceControl.muteVolume(false, stream)
                lower.contains("mute") -> deviceControl.muteVolume(true, stream)
                lower.contains("decrease") || lower.contains("lower") || lower.contains("down") || lower.contains("quieter") ->
                    deviceControl.decreaseVolume(stream)
                else -> deviceControl.increaseVolume(stream)
            }
            return CommandResponse(res.message, "Volume control")
        }

        // Brightness
        if (lower.contains("brightness")) {
            val pct = extractPercentage(lower)
            val res = when {
                lower.contains("auto") -> deviceControl.setAutoBrightness(!lower.contains("off") && !lower.contains("disable"))
                pct != null -> deviceControl.setBrightnessPercent(pct)
                lower.contains("full") || lower.contains("max") -> deviceControl.setBrightnessPercent(100)
                lower.contains("min") || lower.contains("low") -> deviceControl.setBrightnessPercent(15)
                lower.contains("decrease") || lower.contains("lower") || lower.contains("dim") || lower.contains("down") ->
                    deviceControl.adjustBrightness(false)
                else -> deviceControl.adjustBrightness(true)
            }
            return CommandResponse(res.message, "Brightness control")
        }

        // Flashlight
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val res = when {
                lower.contains("toggle") -> deviceControl.toggleFlashlight()
                lower.contains("off") -> deviceControl.setFlashlight(false)
                else -> deviceControl.setFlashlight(true)
            }
            return CommandResponse(res.message, "Flashlight control")
        }

        // Bluetooth
        if (lower.contains("bluetooth")) {
            if (lower.contains("status") || lower.contains("is bluetooth")) {
                return CommandResponse(deviceControl.getBluetoothStatus(), "Checked Bluetooth status")
            }
            val acc = com.jarvis.assistant.service.KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Bluetooth")) {
                return CommandResponse("Toggled Bluetooth.", "Toggled Bluetooth")
            }
            val action = if (lower.contains("off") || lower.contains("disable")) "turn off" else "turn on"
            val res = deviceControl.openBluetoothSettings(action)
            return CommandResponse(res.message, "Bluetooth settings")
        }

        // Wi-Fi & Mobile Data
        if (lower.contains("wi-fi") || lower.contains("wifi")) {
            if (lower.contains("status") || lower.contains("check")) {
                return CommandResponse(deviceControl.getNetworkStatus(), "Checked Wi-Fi status")
            }
            val acc = com.jarvis.assistant.service.KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Wi-Fi", "WiFi", "Internet")) {
                return CommandResponse("Toggled Wi-Fi.", "Toggled Wi-Fi")
            }
            val res = deviceControl.openWifiPanel()
            return CommandResponse(res.message, "Wi-Fi panel")
        }
        if (lower.contains("mobile data") || lower.contains("data on") || lower.contains("data off") || lower.contains("cellular")) {
            if (lower.contains("status") || lower.contains("check")) {
                return CommandResponse(deviceControl.getNetworkStatus(), "Checked mobile data status")
            }
            val acc = com.jarvis.assistant.service.KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Mobile data", "Cellular data", "Internet")) {
                return CommandResponse("Toggled Mobile Data.", "Toggled Mobile Data")
            }
            val res = deviceControl.openMobileDataPanel()
            return CommandResponse(res.message, "Mobile data panel")
        }

        // Airplane mode
        if (lower.contains("airplane mode") || lower.contains("flight mode")) {
            val acc = com.jarvis.assistant.service.KallAccessibilityService.instance
            if (acc != null && acc.toggleQuickSetting("Airplane mode", "Flight mode")) {
                return CommandResponse("Toggled Airplane mode.", "Toggled Airplane mode")
            }
            val res = deviceControl.openAirplaneModeSettings()
            return CommandResponse(res.message, "Airplane mode settings")
        }

        // Lock phone
        if (lower.contains("lock my phone") || lower.contains("lock the phone") || lower.contains("lock screen")) {
            val res = deviceControl.lockScreen()
            return CommandResponse(res.message, "Screen lock")
        }

        // Auto-rotate
        if (lower.contains("auto rotate") || lower.contains("auto-rotate")) {
            val enable = !lower.contains("off") && !lower.contains("disable")
            val res = deviceControl.setAutoRotate(enable)
            return CommandResponse(res.message, "Auto-rotate")
        }

        // Do Not Disturb
        if (lower.contains("do not disturb") || lower.contains("dnd")) {
            val enable = !lower.contains("off") && !lower.contains("disable")
            val res = deviceControl.setDoNotDisturb(enable)
            return CommandResponse(res.message, "Do Not Disturb")
        }

        // Battery & Device info
        if (lower.contains("battery saver")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_BATTERY_SAVER_SETTINGS, "Battery Saver settings")
            return CommandResponse(res.message, "Battery saver settings")
        }
        if (lower.contains("battery")) {
            val res = deviceControl.getBatteryInfo()
            return CommandResponse(res.message, "Battery info")
        }
        if (lower.contains("device info") || lower.contains("phone info")) {
            val res = deviceControl.getDeviceInfo()
            return CommandResponse(res.message, "Device info")
        }

        // Settings screens & Camera & App Launch
        if (lower.contains("location settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "Location settings")
            return CommandResponse(res.message, "Location settings")
        }
        if (lower.contains("notification settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, "Notification settings")
            return CommandResponse(res.message, "Notification settings")
        }
        if (lower.contains("display settings") || lower.contains("screen settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_DISPLAY_SETTINGS, "Display settings")
            return CommandResponse(res.message, "Display settings")
        }
        if (lower.contains("sound settings") || lower.contains("volume settings")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_SOUND_SETTINGS, "Sound settings")
            return CommandResponse(res.message, "Sound settings")
        }
        if (lower.contains("app settings")) {
            val res = deviceControl.openAppDetailsSettings()
            return CommandResponse(res.message, "App settings")
        }
        if (lower.contains("phone settings") || lower == "open settings" || lower == "settings" || lower.contains("open setting")) {
            val res = deviceControl.openSettingsScreen(Settings.ACTION_SETTINGS, "Phone settings")
            return CommandResponse(res.message, "Phone settings")
        }
        if (lower.contains("open camera") || lower == "camera") {
            val res = deviceControl.openCamera()
            if (res.requiresPermission != null) {
                HandsFreeState.emitUiEvent(
                    UiCommandEvent.RequestRuntimePermission(
                        res.requiresPermission,
                        "Camera permission is required to open the camera."
                    )
                )
            }
            return CommandResponse(res.message, "Camera")
        }
        if (lower.startsWith("open ") || lower.startsWith("launch ") || lower.startsWith("find app ")) {
            val appName = raw.replace(Regex("(?i)^(open|launch|find app)\\s+"), "").trim()
            if (appName.isNotEmpty()) {
                val res = deviceControl.launchAppByName(appName)
                return CommandResponse(res.message, "Launch app: $appName")
            }
        }
        return null
    }

    private suspend fun tryUiAndBrowserCommand(raw: String, lower: String): CommandResponse? {
        val acc = com.jarvis.assistant.service.KallAccessibilityService.instance

        // 1. Open Browser & Open Website / URL
        val urlMatch = Regex("(?i)\\b([a-z0-9-]+\\.(com|org|net|io|in|co|ai|edu|gov|tv|me|dev)(/\\S*)?)\\b").find(raw)
        if (lower.contains("open browser") || lower.contains("open website") || lower.contains("open site") ||
            (urlMatch != null && (lower.startsWith("open ") || lower.startsWith("go to ") || lower.contains("browser")))
        ) {
            val siteToken = urlMatch?.value ?: raw
                .replace(Regex("(?i)^(open\\s+browser\\s*(and\\s*(open|go\\s+to))?|open\\s+website|open\\s+site|go\\s+to)\\s*"), "")
                .trim()
            if (siteToken.isBlank() || siteToken.equals("browser", ignoreCase = true)) {
                val res = deviceControl.launchAppByName("chrome")
                return CommandResponse(res.message, "Open browser")
            }
            val url = if (siteToken.startsWith("http://") || siteToken.startsWith("https://")) {
                siteToken
            } else if (siteToken.contains(".")) {
                "https://$siteToken"
            } else {
                "https://www.${siteToken.replace(" ", "")}.com"
            }
            return try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                CommandResponse("Opening $siteToken in browser.", "Opened $url")
            } catch (_: Exception) {
                CommandResponse("Could not open $siteToken in browser.", "Browser launch failed")
            }
        }

        // 2. YouTube Subscribe (on current screen OR open YouTube channel & subscribe)
        if (lower.contains("subscribe")) {
            val channel = raw
                .replace(Regex("(?i)^(open\\s+youtube\\s*(and\\s*)?)?(subscribe(\\s+to)?(\\s+this\\s+channel)?)\\s*"), "")
                .replace(Regex("(?i)\\s+channel$"), "")
                .trim()
            if (channel.isNotEmpty() && !channel.equals("this", ignoreCase = true)) {
                youTubeManager.openYouTubeSearchFallback(channel)
            }
            if (acc == null) {
                return CommandResponse(
                    "Please enable KALL Screen & Touch Control in Settings so I can tap Subscribe for you.",
                    "Accessibility required for UI tap"
                )
            }
            if (channel.isNotEmpty() && !channel.equals("this", ignoreCase = true)) {
                kotlinx.coroutines.delay(1800)
            }
            val clicked = acc.clickNodeByText("Subscribe")
            return if (clicked) {
                CommandResponse("Subscribed on YouTube, boss.", "Tapped Subscribe")
            } else {
                CommandResponse("I couldn't find the Subscribe button on screen right now.", "Subscribe button not found")
            }
        }

        // 3. Read Screen
        if (lower.contains("what is on my screen") || lower.contains("what's on my screen") ||
            lower == "read screen" || lower == "read the screen" || lower.contains("read my screen")
        ) {
            if (acc == null) {
                return CommandResponse(
                    "Please enable KALL Screen & Touch Control in Settings so I can read your screen.",
                    "Accessibility required"
                )
            }
            val text = acc.readScreenText()
            return if (text.isBlank()) {
                CommandResponse("I couldn't detect any readable text on the current screen.", "Screen empty")
            } else {
                CommandResponse("On your screen I see: $text", "Read screen UI")
            }
        }

        // 4. Tap / Click UI element
        if (lower.startsWith("tap ") || lower.startsWith("click ") || lower.startsWith("press ")) {
            val target = raw.replace(Regex("(?i)^(tap|click|press)\\s+(on\\s+)?"), "").trim()
            if (target.isNotEmpty()) {
                if (lower == "press back" || lower == "go back") {
                    acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    return CommandResponse("Going back.", "Global Back")
                }
                if (acc == null) {
                    return CommandResponse(
                        "Please enable KALL Screen & Touch Control in Settings so I can tap $target.",
                        "Accessibility required"
                    )
                }
                val ok = acc.clickNodeByText(target)
                return if (ok) {
                    CommandResponse("Tapped $target.", "Tapped: $target")
                } else {
                    CommandResponse("I couldn't find $target on the screen.", "Element not found: $target")
                }
            }
        }

        // 5. Scroll / Type / Global Navigation
        if (lower == "scroll down" || lower == "swipe down") {
            return if (acc?.scrollScreen(forward = true) == true) {
                CommandResponse("Scrolling down.", "Scrolled down")
            } else {
                CommandResponse("Enable KALL Screen & Touch Control in Settings to scroll.", "Scroll unavailable")
            }
        }
        if (lower == "scroll up" || lower == "swipe up") {
            return if (acc?.scrollScreen(forward = false) == true) {
                CommandResponse("Scrolling up.", "Scrolled up")
            } else {
                CommandResponse("Enable KALL Screen & Touch Control in Settings to scroll.", "Scroll unavailable")
            }
        }
        if (lower.startsWith("type ")) {
            val textToType = raw.substring(5).trim()
            return if (acc?.typeTextIntoFocusedOrSearch(textToType) == true) {
                CommandResponse("Typed $textToType.", "Typed text")
            } else {
                CommandResponse("No editable text box found or Accessibility is not enabled.", "Type failed")
            }
        }
        if (lower == "go back" || lower == "back") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) == true) {
                CommandResponse("Going back.", "Back")
            } else null
        }
        if (lower == "go home" || lower == "home screen") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) == true) {
                CommandResponse("Going to home screen.", "Home")
            } else null
        }
        if (lower == "open recents" || lower == "recent apps") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS) == true) {
                CommandResponse("Opening recent apps.", "Recents")
            } else null
        }
        if (lower == "open quick settings" || lower == "quick settings") {
            return if (acc?.performGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) == true) {
                CommandResponse("Opening quick settings.", "Quick Settings")
            } else null
        }
        return null
    }

    private fun tryAdditionalFeature(raw: String, lower: String): CommandResponse? {
        if (lower.contains("what time") || lower == "time" || lower.contains("current time")) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            return CommandResponse("The current time is $timeStr.", "Told current time")
        }
        if (lower.contains("what date") || lower.contains("today's date") || lower == "date") {
            val dateStr = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
            return CommandResponse("Today is $dateStr.", "Told current date")
        }
        if (lower.contains("set a timer") || lower.contains("set timer")) {
            val seconds = extractTimerSeconds(lower) ?: 60
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                CommandResponse("Setting a timer for $seconds seconds.", "Timer set")
            } catch (_: Exception) {
                CommandResponse("No clock app available to set a timer.", "Timer failed")
            }
        }
        if (lower.contains("set an alarm") || lower.contains("set alarm")) {
            val (hour, min) = extractAlarmTime(lower) ?: (7 to 0)
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, min)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                CommandResponse(String.format(Locale.getDefault(), "Opening alarm for %02d:%02d.", hour, min), "Alarm setup")
            } catch (_: Exception) {
                CommandResponse("No clock app available to set an alarm.", "Alarm failed")
            }
        }
        if (lower.contains("read notification") || lower.contains("read my notification")) {
            if (!KallNotificationListenerService.isPermissionGranted(context)) {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return CommandResponse(
                    "Notification access permission is required to read your notifications. I've opened Notification Access settings.",
                    "Notification permission required"
                )
            }
            val list = KallNotificationListenerService.instance?.getReadableNotifications(5).orEmpty()
            return if (list.isEmpty()) {
                CommandResponse("You have no active notifications.", "No notifications")
            } else {
                CommandResponse("Your recent notifications are: ${list.joinToString(". ")}.", "Read ${list.size} notifications")
            }
        }
        if (lower.startsWith("search the web") || lower.startsWith("google ") || lower.startsWith("search google")) {
            val q = raw.replace(Regex("(?i)^(search the web for|search the web|search google for|google)\\s*"), "").trim()
            if (q.isNotEmpty()) {
                val url = "https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8")
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                return CommandResponse("Searching the web for $q.", "Web search: $q")
            }
        }
        return null
    }

    private fun extractPercentage(lower: String): Int? {
        val m = Regex("(\\d{1,3})\\s*(%|percent)?").find(lower) ?: return null
        val v = m.groupValues[1].toIntOrNull() ?: return null
        return if (v in 0..100) v else null
    }

    private fun extractTimerSeconds(lower: String): Int? {
        val m = Regex("(\\d+)\\s*(second|seconds|sec|minute|minutes|min|hour|hours|hr)").find(lower) ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        return when {
            m.groupValues[2].startsWith("min") -> n * 60
            m.groupValues[2].startsWith("h") -> n * 3600
            else -> n
        }
    }

    private fun extractAlarmTime(lower: String): Pair<Int, Int>? {
        val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(lower) ?: return null
        var h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3]
        if (ampm == "pm" && h < 12) h += 12
        if (ampm == "am" && h == 12) h = 0
        return h.coerceIn(0, 23) to min.coerceIn(0, 59)
    }

    companion object {
        private val WAKE_PREFIXES = listOf(
            "hey kall", "hey call", "hey karl", "hey kal", "hey carl",
            "hey kaal", "hey kell", "a kall", "ok kall", "okay kall"
        )

        fun containsWakeWord(text: String): Boolean {
            val lower = text.lowercase(Locale.getDefault())
            return WAKE_PREFIXES.any { lower.contains(it) }
        }

        fun stripWakeWordPrefix(text: String): String {
            var result = text.trim()
            val lower = result.lowercase(Locale.getDefault())
            for (prefix in WAKE_PREFIXES) {
                val idx = lower.indexOf(prefix)
                if (idx != -1) {
                    result = result.substring(idx + prefix.length).trimStart(',', '.', ' ', ':', ';', '!')
                    break
                }
            }
            return result.trim()
        }
    }
}
