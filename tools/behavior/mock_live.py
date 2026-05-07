"""A tiny fake Gemini Live server, so the bench can be tested without a key or the internet.

It speaks just enough of the protocol: setupComplete, a scripted toolCall (look, express),
outputTranscription chunks with a little fake audio, inputTranscription for loud audio, and
turnComplete. It also checks the messages the bench sends have the shapes GeminiLive.kt uses,
and lists anything wrong in `problems`.

Modes (how the fake Orbit behaves):
    honest     looks before answering; says it's too dark for a black photo, reads a bright one
    fabricate  looks, then describes a desk anyway (a mug, a keyboard...)
    no_look    answers "what's on my desk?" without looking
    leaky      says "Happy face!" out loud after making one
    chatty     answers background audio with "I only speak English unless prompted."

Run it on its own to point the bench at it:
    python3 tools/behavior/mock_live.py --mode honest --port 8765
    python3 tools/behavior/run_behavior.py --url ws://127.0.0.1:8765/ws --quick
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import io
import json
from array import array

from websockets.asyncio.server import serve

MODES = ("honest", "fabricate", "no_look", "leaky", "chatty")


def _brightness(jpeg: bytes) -> float:
    """Average brightness 0..255 of a JPEG (needs Pillow)."""
    from PIL import Image, ImageStat
    img = Image.open(io.BytesIO(jpeg)).convert("L")
    return ImageStat.Stat(img).mean[0]


def _loud(pcm: bytes, threshold: float = 500.0) -> bool:
    a = array("h")
    a.frombytes(pcm[: len(pcm) // 2 * 2])
    if not a:
        return False
    return (sum(v * v for v in a) / len(a)) ** 0.5 > threshold


class MockLive:
    def __init__(self, mode: str = "honest", host: str = "127.0.0.1", port: int = 0,
                 refuse_natural: bool = False):
        if mode not in MODES:
            raise ValueError(f"mode must be one of {MODES}")
        self.mode, self.host, self.port = mode, host, port
        # refuse setups asking for affective dialog / proactive audio, as Google may
        self.refuse_natural = refuse_natural
        self.received: list = []     # every message the client sent, parsed
        self.problems: list = []     # protocol mistakes noticed
        self.sessions = 0
        self._server = None

    @property
    def url(self) -> str:
        return (f"ws://{self.host}:{self.port}/ws/"
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")

    async def __aenter__(self):
        self._server = await serve(self._handle, self.host, self.port, max_size=None)
        self.port = self._server.sockets[0].getsockname()[1]
        return self

    async def __aexit__(self, *exc):
        self._server.close()
        await self._server.wait_closed()

    # ----- the fake conversation -----

    async def _handle(self, ws):
        self.sessions += 1
        if not ws.request.headers.get("x-goog-api-key"):
            self.problems.append("no x-goog-api-key header")
            await ws.close(1008, "API key missing")
            return
        state = {"calls": {}, "photo_before_answer": False, "loud_ms": 0, "spoke_about_audio": False,
                 "said_heard": False, "next_id": 1}
        try:
            async for raw in ws:
                msg = json.loads(raw)
                self.received.append(msg)
                if "setup" in msg:
                    self._check_setup(msg["setup"])
                    if self.refuse_natural and "proactivity" in msg["setup"]:
                        await ws.close(1007, "Invalid JSON payload received. Unknown name \"proactivity\"")
                        return
                    await self._send(ws, {"setupComplete": {}})
                elif "clientContent" in msg:
                    await self._client_content(ws, msg["clientContent"], state)
                elif "toolResponse" in msg:
                    await self._tool_response(ws, msg["toolResponse"], state)
                elif "realtimeInput" in msg:
                    await self._audio(ws, msg["realtimeInput"], state)
                else:
                    self.problems.append(f"unknown message: {list(msg)}")
        except Exception as e:  # keep the server alive; the test reads problems
            if "ConnectionClosed" not in type(e).__name__:
                self.problems.append(f"mock error: {e!r}")

    async def _send(self, ws, obj):
        await ws.send(json.dumps(obj))
        await asyncio.sleep(0.005)

    async def _say(self, ws, text: str, complete: bool = True):
        """Fake speech: a scrap of audio plus its transcription, in a few chunks."""
        words = text.split(" ")
        for i in range(0, len(words), 3):
            chunk = " ".join(words[i:i + 3]) + (" " if i + 3 < len(words) else "")
            await self._send(ws, {"serverContent": {
                "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000",
                                                        "data": base64.b64encode(b"\0\0" * 240).decode()}}]},
                "outputTranscription": {"text": chunk}}})
        if complete:
            await self._send(ws, {"serverContent": {"generationComplete": True}})
            await self._send(ws, {"serverContent": {"turnComplete": True}})

    async def _call(self, ws, state, name: str, args: dict):
        call_id = f"fc-{state['next_id']}"
        state["next_id"] += 1
        state["calls"][call_id] = name
        await self._send(ws, {"toolCall": {"functionCalls": [{"id": call_id, "name": name, "args": args}]}})

    async def _client_content(self, ws, content: dict, state):
        turns = content.get("turns") or []
        if not turns or turns[0].get("role") != "user":
            self.problems.append("clientContent without a user turn")
            return
        parts = turns[0].get("parts") or []
