# KALL LiveKit + Gemini Live Backend

## Architecture
`Android App -> LiveKit WebRTC -> Python LiveKit Agent -> Gemini Live API`

## Gemini Live Model Verification
- `gemini-3.5-flash` is **not** a Live speech-to-speech (`BidiGenerateContent`) model.
- This backend uses **`gemini-3.1-flash-live-preview`** as the default configurable Gemini Live model (`GEMINI_LIVE_MODEL` env var), and also supports `gemini-2.5-flash-native-audio-preview-12-2025`.

## Setup & Run Locally
```bash
cd backend
python -m venv .venv
# Windows: .venv\Scripts\activate
# Linux/macOS: source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
# Fill LIVEKIT_URL, LIVEKIT_API_KEY, LIVEKIT_API_SECRET, GOOGLE_API_KEY, KALL_SERVER_AUTH_TOKEN
```

Start Token Server & LiveKit Agent in two terminals:
```bash
python token_server.py
```
```bash
python agent.py start
```

## Run Backend Unit Tests
```bash
python -m unittest test_backend.py -v
```
