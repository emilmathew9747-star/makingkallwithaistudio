package com.jarvis.assistant.automation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.net.URLEncoder

data class WhatsAppContact(
    val displayName: String,
    val phoneNumber: String
)

class WhatsAppManager(private val context: Context) {

    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun findContactsByName(nameQuery: String): List<WhatsAppContact> {
        if (!hasContactsPermission()) return emptyList()
        val query = nameQuery.trim().lowercase()
        if (query.isEmpty()) return emptyList()

        val results = linkedMapOf<String, WhatsAppContact>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "LOWER(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}) LIKE ?"
        val selectionArgs = arrayOf("%$query%")

        context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx)?.trim() ?: continue
                val rawNum = cursor.getString(numIdx)?.trim() ?: continue
                val normalized = normalizePhone(rawNum)
                if (normalized.isNotEmpty() && !results.containsKey("$name|$normalized")) {
                    results["$name|$normalized"] = WhatsAppContact(name, normalized)
                }
            }
        }
        return results.values.toList()
    }

    fun openWhatsAppApp(): ControlResult {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage("com.whatsapp")
            ?: pm.getLaunchIntentForPackage("com.whatsapp.w4b")
        return if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ControlResult(true, "Opening WhatsApp.")
        } else {
            ControlResult(false, "WhatsApp is not installed on this device.")
        }
    }

    fun openChatWithMessage(phoneNumber: String, message: String?): ControlResult {
        val cleanPhone = phoneNumber.replace("+", "").replace(" ", "")
        val encodedText = if (!message.isNullOrBlank()) {
            "&text=" + URLEncoder.encode(message, "UTF-8")
        } else ""
        val url = "https://api.whatsapp.com/send?phone=$cleanPhone$encodedText"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage("com.whatsapp")
        }
        return try {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
            } else {
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
            if (!message.isNullOrBlank()) {
                val acc = com.jarvis.assistant.service.KallAccessibilityService.instance
                if (acc != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        acc.clickNodeByText("Send")
                    }, 1300)
                    return ControlResult(true, "Opening WhatsApp and sending your message.")
                }
            }
            ControlResult(
                true,
                "Opened WhatsApp with your message ready. Tap send to complete."
            )
        } catch (_: Exception) {
            ControlResult(false, "Unable to open WhatsApp for that contact.")
        }
    }

    fun shareTextViaWhatsApp(text: String): ControlResult {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            ControlResult(true, "Opened WhatsApp share sheet.")
        } catch (_: Exception) {
            ControlResult(false, "WhatsApp is not installed or cannot handle share.")
        }
    }

    fun initiateWhatsAppCall(
        contactName: String,
        phoneNumber: String,
        videoCall: Boolean
    ): ControlResult {
        val mime = if (videoCall) {
            "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
        } else {
            "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
        }

        if (hasContactsPermission()) {
            val dataId = findWhatsAppCallDataId(phoneNumber, mime)
            if (dataId != null) {
                val callIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse("content://com.android.contacts/data/$dataId"), mime)
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (callIntent.resolveActivity(context.packageManager) != null) {
                    return try {
                        context.startActivity(callIntent)
                        val kind = if (videoCall) "video call" else "voice call"
                        ControlResult(
                            true,
                            "Opening WhatsApp $kind interface for $contactName. Confirm in WhatsApp if prompted."
                        )
                    } catch (_: Exception) {
                        // Fall back to opening chat
                        openChatForCallFallback(contactName, phoneNumber, videoCall)
                    }
                }
            }
        }
        return openChatForCallFallback(contactName, phoneNumber, videoCall)
    }

    private fun openChatForCallFallback(
        contactName: String,
        phoneNumber: String,
        videoCall: Boolean
    ): ControlResult {
        val chatResult = openChatWithMessage(phoneNumber, null)
        val kind = if (videoCall) "video call" else "voice call"
        return if (chatResult.success) {
            ControlResult(
                true,
                "WhatsApp does not expose a direct $kind trigger for this contact, so I opened $contactName's chat. Tap the call icon in WhatsApp to start."
            )
        } else {
            chatResult
        }
    }

    private fun findWhatsAppCallDataId(phoneNumber: String, mimeType: String): Long? {
        val digits = phoneNumber.filter { it.isDigit() }.takeLast(10)
        if (digits.isEmpty()) return null
        val projection = arrayOf(
            ContactsContract.Data._ID,
            ContactsContract.Data.DATA1
        )
        val selection = "${ContactsContract.Data.MIMETYPE} = ?"
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            projection,
            selection,
            arrayOf(mimeType),
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
            val dataIdx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
            while (cursor.moveToNext()) {
                val data1 = cursor.getString(dataIdx) ?: ""
                if (data1.filter { it.isDigit() }.endsWith(digits)) {
                    return cursor.getLong(idIdx)
                }
            }
        }
        return null
    }

    private fun normalizePhone(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus) "+$digits" else digits
    }
}
