# MASTER DEVELOPMENT PROMPT --- KALL AI VOICE ASSISTANT

I want to upgrade my **existing application** into a powerful, fully
functional AI personal voice assistant named **KALL**.

## Important project instructions

-   I already have an existing application and project.
-   Do **not** create a new application from scratch.
-   First inspect the existing project, framework, architecture,
    dependencies, UI, and current features.
-   Preserve all existing working features and the current design.
-   Integrate the features below into the existing application.
-   Do not create UI mockups in place of working functionality.
-   Build and test after implementing each major feature.
-   Clearly identify platform restrictions instead of pretending an
    unsupported action works.

# 1. Hands-Free Voice Assistant --- Highest Priority

Create a dedicated **Hands-Free Mode** toggle inside the application.

When enabled:

-   KALL should continue working when the app is minimized or the user
    navigates to the home screen.
-   Support lock-screen operation to the extent allowed by the Android
    version, device manufacturer, and permissions.
-   Use an appropriate Android foreground service with microphone access
    and a persistent notification.
-   Implement reliable, low-power wake-word detection for **"Hey
    Kall"**.
-   Handle microphone permissions, battery optimization guidance, and
    service lifecycle correctly.
-   Support restart after reboot only where Android permits it.
-   Show the real service/listening state; never claim KALL is active if
    it has stopped.
-   Provide a clear way to pause or stop listening.

When the user says **"Hey Kall"**, respond:

> "Yes boss, KALL systems are online. How can I assist you?"

Then listen for the user's command.

Example commands:

-   "Hey Kall, play my favourite song."
-   "Hey Kall, increase volume to 70 percent."
-   "Hey Kall, turn on Bluetooth."
-   "Hey Kall, search for artificial intelligence."
-   "Hey Kall, WhatsApp call Rahul."
-   "Hey Kall, turn on the flashlight."

Also support:

-   "Hey Kall, go to sleep."
-   "Hey Kall, stop listening."
-   "Hey Kall, activate hands-free mode."

Include speech-to-text, text-to-speech, natural conversational
responses, continuous conversation mode, noise handling, configurable
wake-word sensitivity, and voice preferences.

# 2. Short-Term and Long-Term Memory

Implement a real memory system.

## Short-term memory

-   Remember the current conversation and recent commands.
-   Understand references to previous messages.
-   Track the current task and its progress.
-   Maintain conversational context.

Example:

User: "Play a song by Arijit Singh."

User: "Play another one."

KALL should understand that the second command refers to another song by
the same artist.

## Long-term memory

-   Remember user-approved preferences.
-   Remember favourite songs and frequently used commands.
-   Remember preferred response style.
-   Remember information the user explicitly chooses to save.
-   Learn preferences from repeated usage only with appropriate consent.

Requirements:

-   Store memory persistently using an appropriate local database.
-   Encrypt sensitive stored information where appropriate.
-   Let users view, edit, and delete saved memories.
-   Provide an option to disable memory.
-   Never save passwords or authentication secrets.
-   Ask permission before saving personal information.

# 3. YouTube Automation

Create a complete YouTube voice automation system.

Add this settings section:

**Settings → API Configuration → YouTube API Key**

Users must be able to:

-   Enter their own YouTube API key.
-   Save, update, and delete the key securely.
-   Test whether the key is valid.
-   See clear errors for invalid keys, network failures, and quota
    limits.

Never hardcode an API key. Do not expose secrets in logs, source
control, or client-visible error messages.

## Voice commands

1.  "Hey Kall, play Believer."
    -   Search YouTube for the requested song.
    -   Identify relevant results.
    -   Open the YouTube app or an appropriate supported player.
    -   Start playback using an officially supported playback method.
2.  "Hey Kall, search for Python tutorials."
    -   Search YouTube and display relevant results.
3.  "Hey Kall, play this YouTube video."
    -   Play the currently selected video where supported.
4.  "Hey Kall, pause."
    -   Pause playback where the selected playback method supports it.
5.  "Hey Kall, resume."
    -   Resume playback where supported.
6.  "Hey Kall, next song."
    -   Play the next item in the current queue where supported.
7.  "Hey Kall, previous song."
    -   Play the previous item where supported.
8.  "Hey Kall, stop YouTube."
    -   Stop or exit the current playback experience where supported.
9.  "Hey Kall, search for technology news on YouTube."
10. "Hey Kall, play relaxing music."

Use **YouTube Data API v3** for search and video metadata. For playback,
use official YouTube-supported playback methods, app intents/deep links,
or an appropriately licensed embedded player. Do not extract video
streams or bypass YouTube restrictions. Explain any playback limitations
imposed by the chosen method.

# 4. Android Phone Controls

Create a device-control module with voice commands.

## Volume

-   Increase or decrease volume.
-   Mute or unmute where supported.
-   Set media volume to a percentage.
-   Set ringtone and alarm volume where permitted.

Examples: "Set volume to 50 percent." "Set media volume to 75 percent."

## Brightness

-   Increase or decrease screen brightness.
-   Set brightness to a percentage.
-   Enable automatic brightness where supported.
-   Request the required permission or open system settings when needed.

## Bluetooth

-   Turn Bluetooth on or off only where the Android version and app
    privileges allow it.
-   Check Bluetooth status.
-   Open Bluetooth settings when direct control is restricted.

## Wi-Fi and mobile data

-   Check Wi-Fi and mobile-data status.
-   Use supported controls where available.
-   Otherwise open the relevant system settings or panels.
-   Do not claim that a setting changed unless the system confirms it.

## Airplane mode

-   Check airplane-mode status.
-   Open the appropriate system settings.
-   Directly change airplane mode only on devices/Android builds where
    the app has legitimate system-level privileges.

## Other controls

-   Enable battery saver where supported.
-   Enable or disable auto-rotate using permitted mechanisms.
-   Open location settings.
-   Open notification settings.
-   Enable Do Not Disturb with the required permission.
-   Check battery percentage and charging status.
-   Show device information.
-   Open application settings.
-   Open the camera with user permission.
-   Launch installed applications by voice.

## Flashlight

Support:

-   "Turn flashlight on."
-   "Turn flashlight off."
-   "Toggle flashlight."

Use Android-supported camera/torch APIs and handle devices without a
flash unit.

## Lock screen

Support a "Lock my phone" command using a legitimate Android-supported
device-lock mechanism, such as an appropriately configured Device
Administration capability where applicable. Explain the required setup
and permissions. Do not use hidden APIs or security bypasses.

**Important:** Modern Android versions restrict third-party apps from
changing certain system settings directly. For restricted actions, open
the appropriate settings screen or system panel and explain what the
user needs to do. Never show a fake success message.

# 5. WhatsApp Assistant

Integrate WhatsApp workflows using supported Android intents and
WhatsApp capabilities.

## Contacts

-   Request contacts permission only when needed.
-   Read contacts only after the user grants permission.
-   Resolve contact names and handle duplicate names by asking the user
    to choose the correct person.
-   Do not upload the user's contacts without explicit consent.

## Message drafting and confirmation

Example:

User: "Hey Kall, send a WhatsApp message to Rahul saying I will reach in
10 minutes."

KALL should:

1.  Identify Rahul from permitted contacts.
2.  Draft the requested message.
3.  Read the message aloud or show it to the user.
4.  Ask: "Boss, should I send this message?"
5.  Wait for explicit confirmation.
6.  Open WhatsApp with the selected recipient and prepared message using
    a supported method.
7.  Let the user complete sending through the supported WhatsApp
    interface.

Never send a message without confirmation.

Additional commands:

-   Open WhatsApp.
-   Draft a message to a contact.
-   Read a draft aloud.
-   Share text through WhatsApp.
-   Open a particular conversation where supported.

## WhatsApp voice and video calls

Examples:

-   "Hey Kall, WhatsApp call Rahul."
-   "Hey Kall, video call Rahul on WhatsApp."
-   "Hey Kall, open a WhatsApp video call with Mom."

Resolve the contact and launch the appropriate supported WhatsApp
contact or calling interface. If WhatsApp does not expose a supported
direct calling interface, open the relevant contact/conversation and let
the user initiate the call. Do not claim a call has started unless it
has.

# 6. Additional Assistant Features

Implement where supported:

-   Open installed applications by voice.
-   Tell the current time and date.
-   Set alarms and timers.
-   Create reminders.
-   Read notifications only with explicit permission.
-   Search the web.
-   Answer general questions using the configured AI service.
-   Speak answers aloud.
-   Open phone settings.
-   Find installed applications.
-   Launch the camera with permission.
-   Control music playback where supported.
-   Provide battery information.

# 7. Natural-Language Command Engine

Build a central intent-recognition and command-routing system.

Understand different expressions of the same intent.

For example:

-   "Increase volume."
-   "Make the volume louder."
-   "Set volume to 80 percent."
-   "Boss, increase my phone volume."

These should resolve to the correct volume intent.

Use:

-   Speech-to-text.
-   Intent classification.
-   Entity extraction.
-   Context awareness.
-   Command execution.
-   Confirmation handling for sensitive actions.
-   Error recovery and clarification when a command is ambiguous.

Do not rely only on exact predefined phrases.

# 8. User Interface

Integrate the new features into the existing application design. Do not
unnecessarily redesign existing screens.

Add or extend:

1.  Hands-Free Mode on/off toggle.
2.  Microphone and listening status.
3.  Wake-word status.
4.  KALL voice animation.
5.  Conversation history.
6.  Short-term memory controls.
7.  Long-term memory settings.
8.  YouTube API configuration.
9.  Device-control permissions.
10. WhatsApp integration settings.
11. Assistant voice settings.
12. Privacy and security settings.

When listening or executing a command:

-   Show a clear listening animation.
-   Display recognized speech.
-   Show what action KALL is performing.
-   Display truthful success or failure messages.
-   Explain permission requirements clearly.

Keep the interface modern, responsive, polished, and consistent with the
existing application.

# 9. Background Operation and Permissions

Inspect the Android version, target SDK, device constraints, and
existing architecture before implementation.

Use appropriate Android components and permissions, which may include:

-   Foreground services and microphone service type.
-   Microphone permissions.
-   Notification permissions.
-   Contacts permissions.
-   Camera permissions when needed.
-   System brightness permissions when needed.
-   Bluetooth permissions.
-   Device administration only where justified.
-   Battery optimization guidance.
-   Boot receiver only where supported and appropriate.

The user should be able to enable Hands-Free Mode and use the assistant
without keeping the app screen open, subject to Android
background-execution and microphone restrictions.

Explain limitations clearly, including:

-   Microphone access while in the background.
-   Lock-screen operation.
-   Force-stop behavior.
-   Battery optimization.
-   Airplane-mode restrictions.
-   Device-specific manufacturer restrictions.

Never use hidden APIs, security bypasses, or unauthorized accessibility
automation.

# 10. Security and Privacy

-   Never hardcode API keys.
-   Store user-provided credentials securely.
-   Ask for permissions only when needed.
-   Protect personal information.
-   Provide clear privacy settings.
-   Allow users to disable background listening.
-   Provide an obvious way to stop the assistant.
-   Do not record or upload conversations without informed user consent.
-   Do not send messages or perform sensitive actions without the
    required confirmation.
-   Avoid logging credentials, private messages, or unnecessary personal
    data.

# 11. Implementation and Testing Requirements

## Before coding

1.  Inspect the existing project and its file structure.
2.  Identify its programming language and framework.
3.  Understand the current architecture and dependencies.
4.  Identify existing features that must be preserved.
5.  Check which requested features are supported by the current
    platform.
6.  Prepare an integration plan and identify required permissions,
    services, and external API configuration.

## During development

-   Use modular, maintainable architecture.
-   Avoid duplicate background services.
-   Handle API errors and quota limits.
-   Handle permission denial.
-   Handle network disconnection.
-   Handle microphone and audio-focus errors.
-   Add useful, privacy-safe logging.
-   Implement real functionality rather than placeholder buttons.
-   Do not replace working features unnecessarily.

## After development

-   Build the application.
-   Fix compilation and runtime errors.
-   Test each implemented feature.
-   Test hands-free operation with the app minimized.
-   Test wake-word detection.
-   Test supported lock-screen behavior.
-   Test YouTube search and playback.
-   Test phone controls on the target Android version.
-   Test WhatsApp message drafting and confirmation.
-   Test contact matching and duplicate names.
-   Test memory persistence after app restart.
-   Verify that existing features still work.

Provide a clear list of completed features, features requiring user
setup, platform limitations, and tests performed. Do not mark a feature
complete if it is only a UI placeholder.

# 12. Development Priority

Implement in this order:

**Phase 1:** Hands-Free Mode, wake-word detection, background service,
and voice responses.

**Phase 2:** Short-term and long-term memory.

**Phase 3:** YouTube API settings, search, and supported playback.

**Phase 4:** Phone controls, brightness, volume, Bluetooth, Wi-Fi,
flashlight, and other settings.

**Phase 5:** WhatsApp contacts, message drafting, confirmation, and
calling integration.

**Phase 6:** Additional assistant features, UI polish, security, and
full testing.

Do not stop after creating the UI. Build, run, test, and fix the
implementation.

# Final Goal

Create a genuinely working AI voice assistant named **KALL** that can
operate hands-free within Android's supported capabilities, understand
natural speech, remember user-approved information, control supported
phone functions, search and play YouTube videos using supported methods,
and assist with WhatsApp.

**MOST IMPORTANT: Preserve my existing application and integrate
everything into it. Do not create a separate demo project or remove
existing functionality.**
