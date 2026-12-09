package com.jarvis.assistant.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.data.model.GeminiConstants
import com.jarvis.assistant.databinding.ActivitySettingsBinding
import com.jarvis.assistant.receiver.KallDeviceAdminReceiver
import com.jarvis.assistant.service.KallNotificationListenerService
import com.jarvis.assistant.ui.memory.MemoryActivity
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val app by lazy { JarvisApp.instance }
    private val preferences by lazy { app.preferences }

    private val requestContactsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updatePermissionButtons()
        Toast.makeText(this, if (granted) "Contacts granted" else "Contacts denied", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        populateDropdowns()
        loadCurrentSettings()
        setupListeners()
    }

    private fun setupToolbar() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { saveSettings() }
    }

    private fun spinnerAdapter(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun populateDropdowns() {
        val isGrok = preferences.aiProvider == GeminiConstants.PROVIDER_GROK
        updateProviderDropdowns(isGrok)
        binding.spinnerPersonality.adapter = spinnerAdapter(GeminiConstants.SUPPORTED_PERSONALITIES)

        binding.rgAiProvider.setOnCheckedChangeListener { _, checkedId ->
            updateProviderDropdowns(checkedId == R.id.rbProviderGrok)
        }

        binding.spinnerPersonality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                binding.tvPersonalityDesc.text = when (GeminiConstants.SUPPORTED_PERSONALITIES[position]) {
                    GeminiConstants.PERSONALITY_GIRLFRIEND ->
                        "Warm Hinglish • Emotional but natural • Short spoken replies"
                    GeminiConstants.PERSONALITY_PROFESSIONAL ->
                        "Formal English • Precise • No emojis"
                    else ->
                        "Friendly • Helpful • Hinglish or English"
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun updateProviderDropdowns(isGrok: Boolean) {
        binding.layoutGeminiConfig.visibility = if (isGrok) View.GONE else View.VISIBLE
        binding.layoutGrokConfig.visibility = if (isGrok) View.VISIBLE else View.GONE
        if (isGrok) {
            binding.spinnerModel.adapter = spinnerAdapter(GeminiConstants.GROK_SUPPORTED_MODELS)
            binding.spinnerVoice.adapter = spinnerAdapter(GeminiConstants.GROK_SUPPORTED_VOICES)
            GeminiConstants.GROK_SUPPORTED_MODELS.indexOf(preferences.grokModel).takeIf { it >= 0 }
                ?.let { binding.spinnerModel.setSelection(it) }
            GeminiConstants.GROK_SUPPORTED_VOICES.indexOf(preferences.grokVoice).takeIf { it >= 0 }
                ?.let { binding.spinnerVoice.setSelection(it) }
        } else {
            binding.spinnerModel.adapter = spinnerAdapter(GeminiConstants.SUPPORTED_MODELS)
            binding.spinnerVoice.adapter = spinnerAdapter(GeminiConstants.SUPPORTED_VOICES)
            GeminiConstants.SUPPORTED_MODELS.indexOf(preferences.aiModel).takeIf { it >= 0 }
                ?.let { binding.spinnerModel.setSelection(it) }
            GeminiConstants.SUPPORTED_VOICES.indexOf(preferences.voice).takeIf { it >= 0 }
                ?.let { binding.spinnerVoice.setSelection(it) }
        }
    }

    private fun loadCurrentSettings() {
        val isGrok = preferences.aiProvider == GeminiConstants.PROVIDER_GROK
        binding.rbProviderGrok.isChecked = isGrok
        binding.rbProviderGemini.isChecked = !isGrok
        binding.etApiKey.setText(preferences.apiKey)
        binding.etGrokApiKey.setText(preferences.grokApiKey)
        binding.etYouTubeApiKey.setText(preferences.youtubeApiKey)
        binding.etUserName.setText(preferences.userName)

        updateProviderDropdowns(isGrok)
        GeminiConstants.SUPPORTED_PERSONALITIES.indexOf(preferences.personality).takeIf { it >= 0 }
            ?.let { binding.spinnerPersonality.setSelection(it) }

        val sensPct = (preferences.wakeWordSensitivity * 100).toInt().coerceIn(10, 100)
        binding.seekSensitivity.progress = sensPct - 10
        binding.tvSensitivityLabel.text = "Wake-Word Sensitivity: $sensPct%"

        val rate = preferences.ttsSpeechRate
        binding.seekSpeechRate.progress = ((rate - 0.6f) * 100).toInt().coerceIn(0, 120)
        binding.tvSpeechRateLabel.text = String.format(Locale.getDefault(), "Assistant Speech Rate: %.2fx", rate)

        binding.switchContinuousMode.isChecked = preferences.isContinuousMode
        binding.switchStartOnBoot.isChecked = preferences.isStartOnBoot
        binding.switchMemoryEnabled.isChecked = preferences.isMemoryEnabled
        binding.switchAutoLearn.isChecked = preferences.isAutoLearnConsent
        binding.switchWhatsAppConfirm.isChecked = preferences.isWhatsAppConfirmRequired

        updatePermissionButtons()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionButtons()
    }

    private fun updatePermissionButtons() {
        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        binding.btnPermContacts.text = "Contacts Permission: ${if (hasContacts) "GRANTED" else "GRANT"}"

        val canWrite = Settings.System.canWrite(this)
        binding.btnPermWriteSettings.text = "System Brightness / Rotate: ${if (canWrite) "GRANTED" else "GRANT"}"

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        binding.btnPermDnd.text = "Do Not Disturb Access: ${if (nm.isNotificationPolicyAccessGranted) "GRANTED" else "GRANT"}"

        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminActive = dpm.isAdminActive(ComponentName(this, KallDeviceAdminReceiver::class.java))
        binding.btnPermDeviceAdmin.text = "Screen Lock Admin: ${if (adminActive) "ENABLED" else "ENABLE"}"

        val notifActive = KallNotificationListenerService.isPermissionGranted(this)
        binding.btnPermNotifications.text = "Notification Reader: ${if (notifActive) "ENABLED" else "ENABLE"}"

        val accActive = com.jarvis.assistant.service.KallAccessibilityService.isEnabled(this)
        binding.btnPermAccessibility.text = "Screen & Touch UI (Accessibility): ${if (accActive) "ENABLED" else "ENABLE"}"
    }

    private fun setupListeners() {
        binding.btnPasteApiKey.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val pasteData = clip.getItemAt(0).text?.toString()?.trim() ?: ""
                if (pasteData.isNotEmpty()) {
                    binding.etApiKey.setText(pasteData)
                    Toast.makeText(this, "API Key pasted from clipboard", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnPasteGrokApiKey.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val pasteData = clip.getItemAt(0).text?.toString()?.trim() ?: ""
                if (pasteData.isNotEmpty()) {
                    binding.etGrokApiKey.setText(pasteData)
                    Toast.makeText(this, "Grok API Key pasted from clipboard", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTestYouTubeKey.setOnClickListener {
            val key = binding.etYouTubeApiKey.text?.toString()?.trim().orEmpty()
            binding.tvYouTubeKeyStatus.visibility = View.VISIBLE
            binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            binding.tvYouTubeKeyStatus.text = "Testing YouTube API key..."
            lifecycleScope.launch {
                val result = app.youTubeManager.testApiKey(key)
                result.fold(
                    onSuccess = { msg ->
                        binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.status_green))
                        binding.tvYouTubeKeyStatus.text = msg
                    },
                    onFailure = { err ->
                        binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.status_red))
                        binding.tvYouTubeKeyStatus.text = err.message ?: "Invalid key"
                    }
                )
            }
        }

        binding.btnDeleteYouTubeKey.setOnClickListener {
            binding.etYouTubeApiKey.setText("")
            preferences.youtubeApiKey = ""
            binding.tvYouTubeKeyStatus.visibility = View.VISIBLE
            binding.tvYouTubeKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvYouTubeKeyStatus.text = "YouTube API key deleted."
        }

        binding.seekSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvSensitivityLabel.text = "Wake-Word Sensitivity: ${progress + 10}%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        binding.seekSpeechRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val rate = 0.6f + (progress / 100f)
                binding.tvSpeechRateLabel.text = String.format(Locale.getDefault(), "Assistant Speech Rate: %.2fx", rate)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        binding.btnBatteryOpt.setOnClickListener {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                Toast.makeText(this, "Battery optimization is already disabled for KALL.", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnManageMemories.setOnClickListener {
            startActivity(Intent(this, MemoryActivity::class.java))
        }

        binding.btnPermContacts.setOnClickListener {
            requestContactsLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
        binding.btnPermWriteSettings.setOnClickListener {
            app.deviceControlManager.openWriteSettingsPermission()
        }
        binding.btnPermDnd.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        binding.btnPermDeviceAdmin.setOnClickListener {
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val comp = ComponentName(this, KallDeviceAdminReceiver::class.java)
            if (!dpm.isAdminActive(comp)) {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, comp)
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Allow KALL to lock the screen when you say 'Lock my phone'."
                    )
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Device Admin is already enabled.", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnPermNotifications.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        binding.btnPermAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnClearAllData.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear All Data?")
                .setMessage("This deletes all saved memories and conversation history.")
                .setPositiveButton("Clear") { _, _ ->
                    app.memoryManager.clearAllMemories()
                    app.chatRepository.clearHistory()
                    Toast.makeText(this, "Memories and chat history cleared.", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun saveSettings() {
        val isGrok = binding.rbProviderGrok.isChecked
        preferences.aiProvider = if (isGrok) GeminiConstants.PROVIDER_GROK else GeminiConstants.PROVIDER_GEMINI
        preferences.apiKey = binding.etApiKey.text?.toString()?.trim() ?: ""
        preferences.grokApiKey = binding.etGrokApiKey.text?.toString()?.trim() ?: ""
        preferences.youtubeApiKey = binding.etYouTubeApiKey.text?.toString()?.trim() ?: ""
        preferences.userName = binding.etUserName.text?.toString()?.trim() ?: ""
        if (isGrok) {
            preferences.grokModel = binding.spinnerModel.selectedItem as? String ?: GeminiConstants.GROK_DEFAULT_MODEL
            preferences.grokVoice = binding.spinnerVoice.selectedItem as? String ?: "Ara"
        } else {
            preferences.aiModel = binding.spinnerModel.selectedItem as? String ?: GeminiConstants.DEFAULT_MODEL
            preferences.voice = binding.spinnerVoice.selectedItem as? String ?: "Aoede"
        }
        preferences.personality = binding.spinnerPersonality.selectedItem as? String
            ?: GeminiConstants.PERSONALITY_ASSISTANT

        preferences.wakeWordSensitivity = (binding.seekSensitivity.progress + 10) / 100f
        preferences.ttsSpeechRate = 0.6f + (binding.seekSpeechRate.progress / 100f)
        preferences.isContinuousMode = binding.switchContinuousMode.isChecked
        preferences.isStartOnBoot = binding.switchStartOnBoot.isChecked
        preferences.isMemoryEnabled = binding.switchMemoryEnabled.isChecked
        preferences.isAutoLearnConsent = binding.switchAutoLearn.isChecked
        preferences.isWhatsAppConfirmRequired = binding.switchWhatsAppConfirm.isChecked

        Toast.makeText(this, "Settings saved successfully", Toast.LENGTH_SHORT).show()
        finish()
    }
}
