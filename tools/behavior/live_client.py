"""A small Gemini Live client for the behaviour bench.

It speaks the same JSON as GeminiLive.kt: the setup message, text turns (say()), photo turns
(showPhoto()), tool responses (answerTools()/answerLook()) and microphone audio (sendAudio()).
Replies are audio only (the native-audio model can't answer in text), so the bench reads what
Orbit said from outputAudioTranscription, the same text the app uses for captions.

Everything that arrives is kept as a list of events, so a scenario can look at exactly what
happened and when.
"""

from __future__ import annotations

import asyncio
import base64
import json
import time
from dataclasses import dataclass, field
from typing import Awaitable, Callable, Optional

try:
    from websockets.asyncio.client import connect as ws_connect
    from websockets.exceptions import ConnectionClosed
except ImportError as e:  # pragma: no cover
    raise SystemExit("The behaviour bench needs the websockets package (13 or newer): "
                     "pip install -r tools/behavior/requirements.txt") from e

from orbit_prompt import KEY_HEADER, LIVE_URL

SAMPLE_RATE = 16000          # what Orbit's microphone sends (audio/pcm;rate=16000)
CHUNK_MS = 50                # the app sends 50 ms of sound at a time
CHUNK_BYTES = SAMPLE_RATE * 2 * CHUNK_MS // 1000


class LiveError(RuntimeError):
    pass


@dataclass
class Event:
    kind: str        # setup_complete | output_text | input_text | tool_call | turn_complete |
                     # interrupted | audio | go_away | generation_complete | closed | other
    t: float         # seconds since the connection opened
    data: object = None


@dataclass
class Exchange:
    """What came back in one stretch of the conversation."""
    output_text: str = ""
    input_text: str = ""
    tool_calls: list = field(default_factory=list)   # [{"id", "name", "args"}]
    turn_completes: int = 0
    audio_bytes: int = 0
    timed_out: bool = False


ToolHandler = Callable[["LiveSession", dict], Awaitable[None]]


class LiveSession:
    """One conversation. Use as `async with LiveSession(key, setup) as s:`."""

    def __init__(self, key: str, setup: dict, url: str = LIVE_URL, setup_timeout: float = 20.0):
        self.key, self.setup, self.url, self.setup_timeout = key, setup, url, setup_timeout
        self.events: list = []
        self.sent: list = []          # (t, short description) of everything sent, for reports
        self._queue: asyncio.Queue = asyncio.Queue()
        self._ws = None
        self._reader = None
        self._t0 = 0.0
        self.close_reason: Optional[str] = None

    # ----- connection -----

    async def __aenter__(self):
        await self.open()
        return self

    async def __aexit__(self, *exc):
        await self.close()

    def _now(self) -> float:
        return time.monotonic() - self._t0

    async def open(self):
        self._t0 = time.monotonic()
        kwargs = dict(additional_headers={KEY_HEADER: self.key}, max_size=None, open_timeout=20)
        try:
            self._ws = await ws_connect(self.url, **kwargs)
        except Exception as e:
            raise LiveError(f"Couldn't connect to {self.url.split('?')[0]}: {e}") from e
        self._reader = asyncio.create_task(self._read())
        await self._send(self.setup, "setup")
        ev = await self.wait_for("setup_complete", timeout=self.setup_timeout)
        if ev is None:
            if self.close_reason:
                raise LiveError(f"Google closed the connection before setup finished: {self.close_reason}")
            raise LiveError(f"No setupComplete within {self.setup_timeout:.0f} s")

    async def close(self):
        if self._ws is not None:
            try:
                await self._ws.close(1000, "bye")
            except Exception:
                pass
        if self._reader is not None:
            self._reader.cancel()
            try:
                await self._reader
            except (asyncio.CancelledError, Exception):
                pass

    async def _read(self):
        try:
            async for raw in self._ws:
                text = raw.decode("utf-8") if isinstance(raw, (bytes, bytearray)) else raw
                for ev in self._parse(json.loads(text)):
                    self.events.append(ev)
                    await self._queue.put(ev)
        except ConnectionClosed as e:
            rcv = getattr(e, "rcvd", None)
            self.close_reason = f"{rcv.code} {rcv.reason}".strip() if rcv else str(e)
        except Exception as e:  # malformed message etc.
            self.close_reason = f"reader error: {e}"
        ev = Event("closed", self._now(), self.close_reason or "closed")
        self.events.append(ev)
        await self._queue.put(ev)

    def _parse(self, message: dict) -> list:
        """Turns one server message into events, reading the same fields as GeminiLive.handle()."""
        now, out = self._now(), []
        if "setupComplete" in message:
            out.append(Event("setup_complete", now))
        if "goAway" in message:
            out.append(Event("go_away", now, message["goAway"]))
        tool_call = message.get("toolCall")
        if tool_call:
            calls = [{"id": c.get("id"), "name": c.get("name"), "args": c.get("args") or {}}
                     for c in tool_call.get("functionCalls") or []]
            out.append(Event("tool_call", now, calls))
        content = message.get("serverContent")
        if content:
            if content.get("interrupted"):
                out.append(Event("interrupted", now))
            words = (content.get("inputTranscription") or {}).get("text")
            if words:
                out.append(Event("input_text", now, words))
            words = (content.get("outputTranscription") or {}).get("text")
            if words:
                out.append(Event("output_text", now, words))
            for part in (content.get("modelTurn") or {}).get("parts") or []:
                data = (part.get("inlineData") or {}).get("data")
                if data:
                    out.append(Event("audio", now, len(base64.b64decode(data))))
            if content.get("generationComplete"):
                out.append(Event("generation_complete", now))
            if content.get("turnComplete"):
                out.append(Event("turn_complete", now))
        if not out:
            out.append(Event("other", now, list(message.keys())))
        return out

    # ----- sending (same shapes as GeminiLive.kt) -----

    async def _send(self, obj: dict, note: str):
        if self._ws is None:
            raise LiveError("not connected")
        self.sent.append((round(self._now(), 2), note))
        try:
            await self._ws.send(json.dumps(obj))
        except ConnectionClosed as e:
            raise LiveError(f"The connection closed while sending {note}: {self.close_reason or e}") from e
