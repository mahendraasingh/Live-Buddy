"""Orbit's real instructions and tools, read straight from the app's Kotlin source.

The behaviour bench must test exactly what the app ships, so nothing here is copied by hand:
every sentence Gemini is given comes out of GeminiLive.kt and Settings.kt each time the bench
runs. If a constant or paragraph can't be found (it was renamed, moved or reworded beyond
recognition), this module raises ExtractionError instead of guessing: that means the app
changed and the bench needs a matching update.

What's covered (the parts of GeminiLive.instructions() that matter for the scenarios, in the
same order the app uses):
    name intro + nicknames, personality, TRUTHFUL, the woken-by-name note (when applicable),
    LANGUAGE_RULE, QUIET_RULES, the date line, the expressions paragraph, the "tools work
    silently" paragraph, the vision paragraph.
Left out on purpose (they depend on the owner's data, or on features the scenarios don't use):
    web search, weather, screen looks, reminders, memory, diary, friendship, focus, birthday,
    the week's moments, extra context, inner life.

Run it directly to print what the bench sends:  python3 tools/behavior/orbit_prompt.py
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Callable, Mapping, Optional, Union

REPO_ROOT = Path(__file__).resolve().parents[2]
APP_SRC = REPO_ROOT / "app/src/main/java/com/example/companion2"

# The Live API endpoint, exactly as GeminiLive.start() builds it (the key goes in a header)
LIVE_URL = ("wss://generativelanguage.googleapis.com/ws/"
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
KEY_HEADER = "x-goog-api-key"


class ExtractionError(RuntimeError):
    """The app's source no longer has something the bench relies on."""


# ----------------------------------------------------------------------------------------------
# A small reader for Kotlin string expressions:  "..." + "..." with \" escapes, $NAME and ${...}
# ----------------------------------------------------------------------------------------------

@dataclass
class Chain:
    """One Kotlin string expression: literals joined with +, possibly with templates."""
    start: int                      # offset of the first quote in the source
    end: int                        # offset just after the last literal
    parts: list = field(default_factory=list)  # ("text", str) | ("tmpl", expr, braced)

    def display(self) -> str:
        """The text with templates shown as written ($NAME or ${expr}), for finding chains."""
        out = []
        for p in self.parts:
            if p[0] == "text":
                out.append(p[1])
            else:
                out.append("${" + p[1] + "}" if p[2] else "$" + p[1])
        return "".join(out)

    def templates(self) -> list:
        return [p[1] for p in self.parts if p[0] == "tmpl"]

    def render(self, values: Union[Mapping[str, str], Callable[[str], str], None] = None) -> str:
        """The finished text. Each template is looked up in `values` by its expression, or by
        the expression's leading dotted name (settings.companionName.trim()... → settings.companionName)."""
        out = []
        for p in self.parts:
            if p[0] == "text":
                out.append(p[1])
                continue
            out.append(_resolve(p[1], values))
        return "".join(out)


def _resolve(expr: str, values) -> str:
    if callable(values):
        return values(expr)
    values = values or {}
    if expr in values:
        return values[expr]
    lead = re.match(r"[A-Za-z_][\w.]*", expr)
    name = lead.group(0) if lead else expr
    while name:
        if name in values:
            return values[name]
        name = name.rpartition(".")[0]
    raise ExtractionError(f"No value for the Kotlin template ${{{expr}}}")


_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", '"': '"', "'": "'", "\\": "\\", "$": "$"}


def _skip_space_and_comments(src: str, i: int) -> int:
    while i < len(src):
        if src[i].isspace():
            i += 1
        elif src.startswith("//", i):
            nl = src.find("\n", i)
            i = len(src) if nl < 0 else nl + 1
        elif src.startswith("/*", i):
            close = src.find("*/", i + 2)
            if close < 0:
                raise ExtractionError("Unclosed /* comment in Kotlin source")
            i = close + 2
        else:
            break
    return i


def _skip_braced(src: str, i: int) -> int:
    """i is just after the '{' of ${ ... }. Returns the offset of the matching '}'."""
    depth = 1
    while i < len(src):
        c = src[i]
        if c == '"':
            # a string inside the template, e.g. ifBlank { "Orbit" }
            _, i = _read_literal(src, i)
            continue
        if c == "'":
            close = src.find("'", i + 1 + (src[i + 1] == "\\"))
            i = close + 1
            continue
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ExtractionError("Unclosed ${...} template in Kotlin source")


def _read_literal(src: str, i: int):
    """Reads one "..." literal starting at src[i] == '"'. Returns (parts, offset after it)."""
    if src.startswith('"""', i):
        raise ExtractionError(f"Raw (triple-quoted) Kotlin strings aren't supported (offset {i})")
    assert src[i] == '"'
    i += 1
    parts, buf = [], []
    while True:
        if i >= len(src):
            raise ExtractionError("Unterminated Kotlin string literal")
        c = src[i]
        if c == '"':
            i += 1
            break
        if c == "\n":
            raise ExtractionError(f"Line break inside a Kotlin string literal (offset {i})")
        if c == "\\":
            nxt = src[i + 1]
            if nxt == "u":
                buf.append(chr(int(src[i + 2:i + 6], 16)))
                i += 6
                continue
            if nxt not in _ESCAPES:
                raise ExtractionError(f"Unknown Kotlin escape \\{nxt}")
            buf.append(_ESCAPES[nxt])
            i += 2
            continue
        if c == "$":
            m = re.match(r"[A-Za-z_]\w*", src[i + 1:])
            if src.startswith("${", i):
                close = _skip_braced(src, i + 2)
                if buf:
                    parts.append(("text", "".join(buf)))
                    buf = []
                parts.append(("tmpl", src[i + 2:close].strip(), True))
                i = close + 1
                continue
            if m:
                if buf:
                    parts.append(("text", "".join(buf)))
                    buf = []
                parts.append(("tmpl", m.group(0), False))
                i += 1 + len(m.group(0))
                continue
        buf.append(c)
        i += 1
    if buf:
        parts.append(("text", "".join(buf)))
    return parts, i


def read_chain(src: str, i: int) -> Chain:
    """Reads "a" + "b" + ... starting at the first quote. Stops at anything that isn't another
    literal after a +, e.g. `+ if (...) "x" else ""` stops before the +."""
    i = _skip_space_and_comments(src, i)
    if i >= len(src) or src[i] != '"':
        raise ExtractionError(f"Expected a string literal at offset {i}: {src[i:i + 40]!r}")
    chain = Chain(start=i, end=i)
    parts, i = _read_literal(src, i)
    chain.parts.extend(parts)
    chain.end = i
    while True:
        j = _skip_space_and_comments(src, i)
        if j < len(src) and src[j] == "+":
            k = _skip_space_and_comments(src, j + 1)
            if k < len(src) and src[k] == '"' and not src.startswith('"""', k):
                parts, i = _read_literal(src, k)
                chain.parts.extend(parts)
                chain.end = i
                continue
        break
    # merge neighbouring text parts so "ab" + "cd" is one piece
    merged = []
    for p in chain.parts:
        if merged and p[0] == "text" and merged[-1][0] == "text":
            merged[-1] = ("text", merged[-1][1] + p[1])
        else:
            merged.append(p)
    chain.parts = merged
    return chain


def all_chains(src: str) -> list:
    """Every string expression in a piece of Kotlin, in order (skipping comments and chars)."""
    chains, i = [], 0
    while i < len(src):
        c = src[i]
        if src.startswith("//", i) or src.startswith("/*", i):
            i = _skip_space_and_comments(src, i)
            continue
        if c == "'":
            i = src.find("'", i + 1 + (src[i + 1] == "\\")) + 1
            continue
        if src.startswith('"""', i):
            close = src.find('"""', i + 3)
            i = len(src) if close < 0 else close + 3
            continue
        if c == '"':
            chain = read_chain(src, i)
            chains.append(chain)
            i = chain.end
            continue
        i += 1
    return chains


def find_chain(src: str, anchor: str, what: str) -> Chain:
    """The one string expression in `src` whose text contains `anchor` (templates as written)."""
    found = [c for c in all_chains(src) if anchor in c.display()]
    if not found:
        raise ExtractionError(f"Couldn't find {what} (text containing {anchor!r}). The app changed: "
                              "update tools/behavior/orbit_prompt.py to match.")
    if len(found) > 1:
        raise ExtractionError(f"Found {len(found)} strings containing {anchor!r} for {what}; "
                              "make the anchor more specific.")
    return found[0]


def const_chain(src: str, name: str, file_label: str = "source") -> Chain:
    """`const val NAME = "..." + "..."` (or plain `val`)."""
    m = re.search(r"^\s*(?:const\s+)?val\s+" + re.escape(name) + r"\s*=\s*", src, re.M)
    if not m:
        raise ExtractionError(f"Couldn't find the constant {name} in {file_label}. The app changed: "
                              "update tools/behavior/orbit_prompt.py to match.")
    return read_chain(src, m.end())


def const_string(src: str, name: str, file_label: str = "source", values=None) -> str:
    chain = const_chain(src, name, file_label)
    if chain.templates() and values is None:
        raise ExtractionError(f"{name} contains templates {chain.templates()}; values needed")
    return chain.render(values)


def function_body(src: str, signature_regex: str, label: str) -> str:
    """The text of a Kotlin function, from its signature to its closing brace (or, for
    expression bodies like `= buildString { ... }` / `= JSONObject()...`, to the next fun)."""
    m = re.search(signature_regex, src)
    if not m:
        raise ExtractionError(f"Couldn't find {label} in the source. The app changed: update "
                              "tools/behavior/orbit_prompt.py to match.")
    start = m.start()
    nxt = re.compile(r"^\s*(?:private |internal |override |public )*fun ", re.M).search(src, m.end())
    return src[start:nxt.start() if nxt else len(src)]


def string_list(src: str, name: str, file_label: str) -> list:
    """`val NAME = listOf("a", "b", ...)`."""
    m = re.search(r"\bval\s+" + re.escape(name) + r"\s*=\s*listOf\(", src)
    if not m:
        raise ExtractionError(f"Couldn't find the list {name} in {file_label}.")
    depth, i = 1, m.end()
    while depth and i < len(src):
        if src[i] == '"':
            _, i = _read_literal(src, i)
            continue
        depth += {"(": 1, ")": -1}.get(src[i], 0)
        i += 1
    items = [c.render() for c in all_chains(src[m.end():i - 1])]
    if not items:
        raise ExtractionError(f"The list {name} in {file_label} is empty")
    return items


def string_map(src: str, name: str, file_label: str) -> dict:
    """`val NAME = linkedMapOf("Key" to "..." + "...", ...)`."""
    m = re.search(r"\bval\s+" + re.escape(name) + r"\s*=\s*(?:linkedMapOf|mapOf|hashMapOf)\(", src)
    if not m:
        raise ExtractionError(f"Couldn't find the map {name} in {file_label}.")
    result, i = {}, m.end()
    while True:
        i = _skip_space_and_comments(src, i)
        if src[i] == ")":
            break
        key = read_chain(src, i)
        i = _skip_space_and_comments(src, key.end)
        if not src.startswith("to", i):
            raise ExtractionError(f"Unexpected text in {name}: {src[i:i + 30]!r}")
        value = read_chain(src, i + 2)
        result[key.render()] = value.render()
        i = _skip_space_and_comments(src, value.end)
        if src[i] == ",":
            i += 1
    if not result:
        raise ExtractionError(f"The map {name} in {file_label} is empty")
    return result


# ----------------------------------------------------------------------------------------------
