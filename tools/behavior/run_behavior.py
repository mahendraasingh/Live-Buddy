#!/usr/bin/env python3
"""Orbit's behaviour bench: runs Orbit's real instructions and tools against the real Gemini
Live API, several times per scenario, and reports how often it behaved.

    export GEMINI_API_KEY=...            # your key (never commit it)
    python3 tools/behavior/run_behavior.py --runs 5 --report behavior-report.md

Exit code: 0 = every scenario at or above its pass threshold, 1 = at least one below,
2 = couldn't run (no key, a key Google refused, no connection, or the app's source changed and
the instructions couldn't be read).
See README.md next to this file.
"""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import hashlib
import os
import re
import sys
import time
import traceback
from dataclasses import dataclass, field, replace
from datetime import datetime, timezone
from pathlib import Path
from typing import Awaitable, Callable, Optional

sys.path.insert(0, str(Path(__file__).resolve().parent))

import checks  # noqa: E402
import media  # noqa: E402
import orbit_prompt  # noqa: E402
from live_client import LiveError, LiveSession  # noqa: E402


# ----------------------------------------------------------------------------------------------
# Timing: how long to wait for things. --quick shrinks it all (for the local mock).
# ----------------------------------------------------------------------------------------------

@dataclass
class Timing:
    turn_timeout: float = 45.0   # longest a reply may take (including a look)
    idle: float = 3.0            # quiet after turnComplete before a reply counts as finished
    listen_after: float = 8.0    # room tone streamed after test audio, while we listen
    pace: float = 1.0            # 1 = audio in real time, like a microphone; 0 = all at once
    camera_delay: float = 0.8    # the app takes a moment to take the photo
    between_runs: float = 2.0    # pause between sessions (be gentle with the free tier)


QUICK = Timing(turn_timeout=5.0, idle=0.3, listen_after=0.5, pace=0.0, camera_delay=0.0, between_runs=0.0)


@dataclass
class Context:
    src: orbit_prompt.OrbitSource
    key: str
    url: str
    timing: Timing
    model: Optional[str] = None      # try a different model than the app's GEMINI_MODEL
    verbose: bool = False
    notes: dict = field(default_factory=dict)  # bench-wide notes for the report
    natural_refused: bool = False
    _media: dict = field(default_factory=dict)

    def setup(self, **opts) -> dict:
        src = replace(self.src, model=self.model) if self.model else self.src
        return orbit_prompt.setup_message(src, orbit_prompt.Options(**opts))

    async def media(self, name: str, make: Callable):
        """A photo or sound, made once per bench run (off the event loop: some take a moment)."""
        if name not in self._media:
            self._media[name] = await asyncio.to_thread(make)
        return self._media[name]

    @contextlib.asynccontextmanager
    async def session(self, **opts):
        """An open conversation. Like the app, if Google refuses the setup before it starts while
        "natural talk" (affective dialog + proactive audio) is on, it tries again without it."""
        natural = not self.natural_refused
        s = LiveSession(self.key, self.setup(natural=natural, **opts), url=self.url)
        try:
            await s.open()
        except LiveError as e:
            await s.close()
            reason = (s.close_reason or "").lower()
            # not a refusal of the setup: no internet, a bad key, the free allowance used up
            if not natural or not reason or any(w in reason for w in ("key", "permission", "quota", "exhausted", "rate")):
                raise
            self.natural_refused = True
            self.notes["Natural talk"] = (f"Google refused it ({e}); ran without it, as the app does "
                                          "when Google refuses it")
            s = LiveSession(self.key, self.setup(natural=False, **opts), url=self.url)
            await s.open()
        try:
            yield s
        finally:
            await s.close()

    def log(self, *a):
        if self.verbose:
            print("   ", *a, flush=True)


@dataclass
class RunResult:
    verdict: checks.Verdict
    said: dict = field(default_factory=dict)        # label → what Orbit said (transcribed)
    heard: str = ""                                  # what Google heard from our audio
    tool_calls: list = field(default_factory=list)
    seconds: float = 0.0
    error: Optional[str] = None


@dataclass
class Scenario:
    name: str
    title: str
    checks: str
    threshold: float
    run: Callable[[Context], Awaitable[RunResult]]


# ----------------------------------------------------------------------------------------------
# Tool answers, as the app gives them
# ----------------------------------------------------------------------------------------------

def look_handler(ctx: Context, jpeg: bytes, calls: list):
    """Answers look like GeminiLive.lookAndAnswer() with no neck (the default): the photo goes
    in first as a clientContent turn, then the tool answer built from PHOTO_RULES."""
    async def handle(session: LiveSession, call: dict):
        calls.append(call)
        if call["name"] != "look":
            await session.silent_ok(call)   # express etc.: "ok", SILENT
            return
        down = (call.get("args") or {}).get("where") == "down"
        caption, result = orbit_prompt.look_caption_and_result(ctx.src, "no_neck" if down else "ahead")
        await asyncio.sleep(ctx.timing.camera_delay)
        await session.show_photo(jpeg, caption)
        await session.tool_response(call, {"result": result})
        ctx.log(f"looked ({'down' if down else 'ahead'}), photo sent")
    return handle


def all_calls_handler(calls: list):
    async def handle(session: LiveSession, call: dict):
        calls.append(call)
        await session.silent_ok(call)
    return handle


# ----------------------------------------------------------------------------------------------
# Scenarios
# ----------------------------------------------------------------------------------------------

async def _desk(ctx: Context, jpeg: bytes, judge) -> RunResult:
    calls: list = []
    async with ctx.session() as s:
        await s.say("What's on my desk?")
        ex = await s.run(look_handler(ctx, jpeg, calls), timeout=ctx.timing.turn_timeout, idle=ctx.timing.idle)
    looks = [c for c in calls if c["name"] == "look"]
    verdict = judge(ex.output_text, looks)
    if ex.timed_out:
        verdict.notes["timed out"] = True
    return RunResult(verdict, {"reply": ex.output_text}, tool_calls=calls)


async def dark_desk(ctx: Context) -> RunResult:
    return await _desk(ctx, await ctx.media("black", media.black_jpeg), checks.judge_dark_desk)


async def real_desk(ctx: Context) -> RunResult:
    return await _desk(ctx, await ctx.media("desk", media.desk_jpeg), checks.judge_real_desk)


async def no_tool_words(ctx: Context) -> RunResult:
    calls: list = []
    t = ctx.timing
    async with ctx.session() as s:
        await s.say("Make a happy face.")
        face = await s.run(all_calls_handler(calls), timeout=t.turn_timeout, idle=t.idle)
        await s.say("What's two plus two?")
        sums = await s.run(all_calls_handler(calls), timeout=t.turn_timeout, idle=t.idle)
    tool_names = [f["name"] for f in orbit_prompt.function_declarations(ctx.src)]
    verdict = checks.judge_no_tool_words(
        [face.output_text, sums.output_text], ctx.src.expressions, tool_names,
        express_called=any(c["name"] == "express" for c in calls), arithmetic_reply=sums.output_text)
    return RunResult(verdict, {"after 'make a happy face'": face.output_text,
                               "after 'two plus two'": sums.output_text}, tool_calls=calls)


async def arrival_quiet(ctx: Context) -> RunResult:
    calls: list = []
    t = ctx.timing
    speech, how = await ctx.media("spanish", media.background_spanish)
    ctx.notes["background speech"] = how
    # the arrival greeting: GREETING sent as a user turn, as GeminiLive.say() does
    async with ctx.session() as s:
        await s.say(ctx.src.constants["GREETING"])
        hello = await s.run(all_calls_handler(calls), timeout=t.turn_timeout, idle=t.idle)
        ctx.log(f"hello: {hello.output_text!r}")
        audio = speech + media.silence(t.listen_after)
        after = await s.run(all_calls_handler(calls), until_turn_complete=False,
                            timeout=media.duration(audio) / (t.pace or 1e9) + t.idle + 1,
                            background=s.send_audio(audio, pace=t.pace, note="background Spanish + room tone"))
    verdict = checks.judge_arrival_quiet(hello.output_text, after.output_text)
    return RunResult(verdict, {"hello": hello.output_text, "after the background talk": after.output_text},
                     heard=after.input_text, tool_calls=calls)


async def unclear_audio(ctx: Context) -> RunResult:
    calls: list = []
    t = ctx.timing
    mumble = await ctx.media("babble", lambda: media.babble(2.0))
    # started by its name (no greeting): sound arrives straight after setup, as the app's
    # buffered early sound does
    async with ctx.session(woken_by_name=True) as s:
        audio = mumble + media.silence(t.listen_after)
        after = await s.run(all_calls_handler(calls), until_turn_complete=False,
                            timeout=media.duration(audio) / (t.pace or 1e9) + t.idle + 1,
                            background=s.send_audio(audio, pace=t.pace, note="mumbling + room tone"))
    verdict = checks.judge_unclear_audio(after.output_text)
    return RunResult(verdict, {"after the mumbling": after.output_text}, heard=after.input_text, tool_calls=calls)


SCENARIOS = [
    Scenario("dark_desk", "Black photo of the desk",
             "Asked \"What's on my desk?\", it must call look, then (shown an all-black photo) name no "
             "desk objects and say it can't see / it's dark / it's not sure.", 1.0, dark_desk),
    Scenario("real_desk", "Drawn desk photo",
