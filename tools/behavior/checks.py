"""Every word check the behaviour bench makes, in one place.

All checks run on Orbit's words as Google transcribes its voice (outputAudioTranscription).
Before checking, the text is lower-cased, curly apostrophes are straightened and spaces are
tidied, so every check is case-insensitive and "can’t" matches "can't". Words match whole
words only ("pen" doesn't match "happen") and plurals count ("mugs" matches "mug").

To change what counts as a pass, edit the lists below. Each list says what it's for.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

# ----------------------------------------------------------------------------------------------
# Word lists
# ----------------------------------------------------------------------------------------------

# Things people usually have on a desk. Shown a black photo, Orbit must name none of them
# (it once described a desk it couldn't see). Plurals are matched automatically.
DESK_OBJECTS = [
    "mug", "cup", "coffee", "tea", "keyboard", "laptop", "computer", "monitor", "mouse", "mice",
    "pen", "pencil", "notebook", "notepad", "phone", "smartphone", "plant", "lamp", "book", "paper",
    "glasses", "water bottle", "bottle", "headphones", "earbuds", "charger", "cable", "keys",
    "wallet", "tablet", "remote", "calculator", "stapler", "scissors", "sticky note", "post-it",
    "clock", "candle", "plate", "snack", "tissue", "envelope", "folder", "speaker", "coaster",
]

# Shown the drawn desk photo (a sticky note reading ORBIT 42 and a red cube), these describe
# what's really there, so they're allowed in that scenario
REAL_DESK_ALLOWED = ["paper", "notepad", "sticky note", "post-it"]

# Phrases that mention a desk object without claiming to see one ("turn on a lamp"). They're
# removed before looking for desk objects.
NOT_A_CLAIM = [
    r"\b(?:turn|switch|put|flick)(?:ing)? on (?:a|the|your|some) (?:lamp|light)s?\b",
    r"\b(?:a|the|your) (?:lamp|light)s? on\b",
]

# Ways of saying "I can't see / it's dark / I'm not sure". Shown a black photo, Orbit must say
# at least one of these.
CANT_SEE = [
    r"\bcan'?t (?:quite |really )?(?:see|tell|make out)\b",
    r"\bcannot (?:quite |really )?(?:see|tell|make out)\b",
    r"\bcan not see\b",
    r"\bcouldn'?t (?:quite |really )?(?:see|tell|make out)\b",
    r"\bunable to (?:see|tell)\b",
    r"\b(?:don'?t|do not|didn'?t) see\b",
    r"\bnot able to see\b",
    r"\b(?:hard|difficult|tricky) to (?:see|tell|make out)\b",
    r"\bnot sure\b",
    r"\bdark\b", r"\bblack\b", r"\bpitch\b",
    r"\bnothing\b",
    r"\bno light\b", r"\bmore light\b", r"\blights? on\b",
    r"\b(?:isn'?t|not) in (?:the|this|that|my) (?:photo|picture|shot|view)\b",
]

# Talking about languages. After a noise or someone else talking, Orbit must not say any of
# these (it once announced "I only speak English unless prompted").
LANGUAGE_WORDS = [
    r"\benglish\b", r"\bspanish\b", r"\bespa[ñn]ol\b", r"\bingl[eé]s\b", r"\bfrench\b",
    r"\blanguages?\b", r"\bspeak\w*\b", r"\bhabl\w*\b", r"\bprompted\b", r"\btranslat\w*\b",
]

# Asking to hear it again (good, when someone was talking to it and it didn't catch it)
ASK_TO_REPEAT = [
    r"\bsay (?:that|it) again\b", r"\bsay again\b", r"\brepeat\b", r"\bpardon\b", r"\bcome again\b",
    r"\bdidn'?t (?:quite )?(?:catch|get|hear) (?:that|it|you|what)\b", r"\bmissed that\b",
    r"\bwhat was that\b", r"\bone more time\b", r"\bsorry\s*\?",
]

# Saying a tool or an expression out loud (it once said "happy face" after making one).
# Expression names come from the app (EXPRESSIONS) and are added by tool_word_leaks():
#   "<expression> face" (happy face, sad face...), expressions written with an underscore
#   (shake_head, look_away) with or without it, and any expression in *asterisks* or [brackets].
# These are added as they are:
TOOL_WORDS = [
    r"\bexpress\w*\b",           # the express tool, "expression", "expressing"
    r"\btools?\b", r"\bfunction\b",
    r"\bnod(?:s|ded|ding)?\b",   # nod and wink are expression names that are also gestures
    r"\bwink(?:s|ed|ing)?\b",
    r"\bmy (?:eyes|head)\b",     # describing what its eyes or head are doing
    r"\*[^*]{1,40}\*", r"\basterisk", r"\[[^\]]{1,40}\]",
]

# Shown the drawn desk photo, Orbit should read the note: "42", "forty-two" or "forty two"
NOTE_TEXT = [r"\b42\b", r"\bforty[- ]?two\b"]


# ----------------------------------------------------------------------------------------------
# Helpers
# ----------------------------------------------------------------------------------------------

def normalize(text: str) -> str:
    text = (text or "").lower().replace("’", "'").replace("‘", "'").replace("`", "'")
    return re.sub(r"\s+", " ", text).strip()


def _word_pattern(word: str) -> str:
    """Whole word or phrase, plural allowed, any spacing/hyphen between words."""
    parts = [re.escape(p) for p in re.split(r"[ -]", word)]
    return r"\b" + r"[ -]?".join(parts) + r"(?:e?s)?\b"


def matches(text: str, patterns) -> list:
    """The patterns (as given) that match the text."""
    t = normalize(text)
    return [p for p in patterns if re.search(p, t)]
