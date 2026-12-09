"""
KALL LiveKit Voice Agent powered by Google Gemini Live API.
Architecture: Android App -> LiveKit WebRTC -> LiveKit Agent -> Gemini Live API.
Dispatches validated Android automation commands over LiveKit Data Channel ("kall_command")
and awaits real execution results ("kall_result") before reporting to the user.
"""
import asyncio
import json
import logging
import os
import uuid
from typing import Any

from dotenv import load_dotenv
from livekit import rtc
from livekit.agents import (
    Agent,
    AgentSession,
    JobContext,
    RunContext,
    WorkerOptions,
    cli,
    function_tool,
)
from livekit.plugins import google

load_dotenv()

logger = logging.getLogger("kall-agent")
logger.setLevel(logging.INFO)

# Configurable Gemini Live speech-to-speech model ID.
# Note: gemini-3.5-flash is NOT a Live speech-to-speech model.
# Preferred Live model: gemini-3.1-flash-live-preview
# Supported alternative: gemini-2.5-flash-native-audio-preview-12-2025
DEFAULT_GEMINI_LIVE_MODEL = "gemini-3.1-flash-live-preview"


class AndroidCommandBridge:
    """Routes authorized tool commands to the connected Android participant and awaits real results."""

    def __init__(self, room: rtc.Room) -> None:
        self.room = room
        self.pending: dict[str, asyncio.Future[dict[str, Any]]] = {}
        self.latest_memory_block: str = ""

    def on_data_received(self, packet: rtc.DataPacket) -> None:
        try:
            payload = json.loads(packet.data.decode("utf-8"))
        except Exception:
            return

        if packet.topic == "kall_result":
            req_id = str(payload.get("id", ""))
            fut = self.pending.pop(req_id, None)
            if fut and not fut.done():
                fut.set_result(payload)
        elif packet.topic == "kall_memory_sync":
            self.latest_memory_block = str(payload.get("memoryBlock", ""))

    async def execute(self, command: str, timeout_sec: float = 15.0) -> str:
        clean_cmd = command.strip()
        if not clean_cmd:
            return "Error: Empty command received."

        req_id = uuid.uuid4().hex
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[dict[str, Any]] = loop.create_future()
        self.pending[req_id] = fut

        message = json.dumps({"id": req_id, "command": clean_cmd}).encode("utf-8")
        try:
            await self.room.local_participant.publish_data(
                message,
                reliable=True,
                topic="kall_command",
            )
            result = await asyncio.wait_for(fut, timeout=timeout_sec)
            spoken = str(result.get("spokenText", "Command processed."))
            success = bool(result.get("success", True))
            logger.info("Android command '%s' -> success=%s, reply=%s", clean_cmd, success, spoken)
            return spoken
        except asyncio.TimeoutError:
            self.pending.pop(req_id, None)
            logger.warning("Timed out waiting for Android execution: %s", clean_cmd)
            return "Android device did not respond in time. Please ensure KALL is active and connected."
        except Exception as exc:
            self.pending.pop(req_id, None)
            logger.exception("Failed dispatching Android command: %s", exc)
            return f"Failed to send command to Android device: {exc}"


def build_instructions(user_name: str, personality: str, memory_block: str) -> str:
    mem_section = f"\n[Long-Term & Short-Term Memory]\n{memory_block}\n" if memory_block else ""
    return (
        f"You are KALL, an intelligent, fast, real-time personal AI assistant for {user_name}.\n"
        f"Personality mode: {personality}.\n"
        f"{mem_section}\n"
        "MANDATORY RULES:\n"
        "1. Whenever the user asks to perform ANY Android phone action (open app/website, WhatsApp message/call, "
        "YouTube search/play/subscribe/pause/resume/next/previous, brightness, volume, flashlight, Wi-Fi, "
        "Mobile Data, Bluetooth, Airplane mode, lock screen, battery status, alarm/timer, read screen, tap/scroll/type, "
        "or remember/recall a memory), IMMEDIATELY call `execute_android_command`.\n"
        "2. When you just asked a confirmation question (e.g. WhatsApp 'Should I send this message?' or saving memory) "
        "and the user replies 'yes', 'no', 'cancel', or a contact choice, IMMEDIATELY call `execute_android_command` "
        "with their exact reply (e.g. 'yes' or 'no').\n"
        "3. NEVER pretend a command succeeded if `execute_android_command` returned an error or permission request.\n"
        "4. Keep spoken replies concise (1-2 crisp sentences), natural, and free of markdown symbols or emojis."
    )


class KallAssistant(Agent):
    def __init__(self, bridge: AndroidCommandBridge, instructions: str) -> None:
        super().__init__(instructions=instructions)
        self.bridge = bridge

    @function_tool()
    async def execute_android_command(
        self,
        context: RunContext,
        command: str,
    ) -> str:
        """
        Execute a validated natural-language command on the user's Android phone and return the real result.
        """
        return await self.bridge.execute(command)


async def entrypoint(ctx: JobContext) -> None:
    await ctx.connect()
    bridge = AndroidCommandBridge(ctx.room)
    ctx.room.on("data_received", bridge.on_data_received)

    # Read user metadata from participant if provided by token_server
    user_name = "Boss"
    personality = "Assistant Mode"
    memory_block = ""
    for participant in ctx.room.remote_participants.values():
        if participant.metadata:
            try:
                meta = json.loads(participant.metadata)
                user_name = meta.get("userName", user_name)
                personality = meta.get("personality", personality)
                memory_block = meta.get("memoryBlock", memory_block)
            except Exception:
                pass

    model_id = os.getenv("GEMINI_LIVE_MODEL", DEFAULT_GEMINI_LIVE_MODEL).strip()
    voice_name = os.getenv("GEMINI_VOICE", "Aoede").strip()
    logger.info("Starting KALL LiveKit Agent with Gemini Live model=%s, voice=%s", model_id, voice_name)

    session = AgentSession(
        llm=google.realtime.RealtimeModel(
            model=model_id,
            voice=voice_name,
            temperature=0.7,
        )
    )

    instructions = build_instructions(user_name, personality, memory_block)
    await session.start(
        room=ctx.room,
        agent=KallAssistant(bridge=bridge, instructions=instructions),
    )

    await session.generate_reply(
        instructions=f"Greet {user_name} briefly in one short sentence as KALL online via LiveKit."
    )


if __name__ == "__main__":
    cli.run_app(WorkerOptions(entrypoint_fnc=entrypoint))
