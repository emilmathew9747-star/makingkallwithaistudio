"""
Secure LiveKit Token Server for KALL Android Assistant.
Generates short-lived WebRTC room tokens using LIVEKIT_API_KEY and LIVEKIT_API_SECRET
without ever exposing LiveKit secrets or Gemini API keys to the Android APK.
"""
import json
import os
import re
import time
import jwt
from aiohttp import web
from dotenv import load_dotenv

load_dotenv()

ROOM_NAME_RE = re.compile(r"^[a-zA-Z0-9_-]{3,64}$")


def create_livekit_token(
    api_key: str,
    api_secret: str,
    room_name: str,
    identity: str,
    metadata: dict | None = None,
    ttl_seconds: int = 3600,
) -> str:
    """Create a signed LiveKit JWT access token (HS256)."""
    if not api_key or not api_secret:
        raise ValueError("LIVEKIT_API_KEY and LIVEKIT_API_SECRET must be configured on the backend.")
    if not ROOM_NAME_RE.match(room_name):
        raise ValueError("Invalid roomName. Use 3-64 alphanumeric, dash, or underscore characters.")
    if not identity or len(identity) > 64:
        raise ValueError("Invalid participant identity.")

    now = int(time.time())
    payload = {
        "iss": api_key,
        "sub": identity,
        "nbf": now,
        "exp": now + ttl_seconds,
        "video": {
            "roomJoin": True,
            "room": room_name,
            "canPublish": True,
            "canSubscribe": True,
            "canPublishData": True,
        },
    }
    if metadata:
        payload["metadata"] = json.dumps(metadata)

    return jwt.encode(payload, api_secret, algorithm="HS256")


async def handle_health(request: web.Request) -> web.Response:
    return web.json_response(
        {
            "status": "ok",
            "service": "kall-token-server",
            "geminiLiveModel": os.getenv("GEMINI_LIVE_MODEL", "gemini-3.1-flash-live-preview"),
            "livekitConfigured": bool(os.getenv("LIVEKIT_URL") and os.getenv("LIVEKIT_API_KEY")),
        }
    )


async def handle_token(request: web.Request) -> web.Response:
    expected_auth = os.getenv("KALL_SERVER_AUTH_TOKEN", "").strip()
    if expected_auth:
        auth_header = request.headers.get("Authorization", "")
        if auth_header != f"Bearer {expected_auth}":
            return web.json_response({"error": "Unauthorized"}, status=401)

    try:
        body = await request.json()
    except Exception:
        return web.json_response({"error": "Invalid JSON body"}, status=400)

    room_name = str(body.get("roomName", "kall-room-default")).strip()
    identity = str(body.get("participantName", f"kall-android-{int(time.time())}")).strip()
    user_name = str(body.get("userName", "Boss")).strip()[:40]
    personality = str(body.get("personality", "Assistant Mode")).strip()[:40]
    memory_block = str(body.get("memoryBlock", "")).strip()[:2000]

    api_key = os.getenv("LIVEKIT_API_KEY", "").strip()
    api_secret = os.getenv("LIVEKIT_API_SECRET", "").strip()
    livekit_url = os.getenv("LIVEKIT_URL", "").strip()

    if not livekit_url or not api_key or not api_secret:
        return web.json_response(
            {"error": "Server LiveKit credentials are not configured."},
            status=500,
        )

    try:
        token = create_livekit_token(
            api_key=api_key,
            api_secret=api_secret,
            room_name=room_name,
            identity=identity,
            metadata={
                "userName": user_name,
                "personality": personality,
                "memoryBlock": memory_block,
            },
        )
    except ValueError as e:
        return web.json_response({"error": str(e)}, status=400)

    return web.json_response(
        {
            "token": token,
            "livekitUrl": livekit_url,
            "roomName": room_name,
            "geminiLiveModel": os.getenv("GEMINI_LIVE_MODEL", "gemini-3.1-flash-live-preview"),
        }
    )


def build_app() -> web.Application:
    app = web.Application()
    app.router.add_get("/health", handle_health)
    app.router.add_post("/token", handle_token)
    return app


if __name__ == "__main__":
    host = os.getenv("TOKEN_SERVER_HOST", "0.0.0.0")
    port = int(os.getenv("TOKEN_SERVER_PORT", "8080"))
    web.run_app(build_app(), host=host, port=port)
