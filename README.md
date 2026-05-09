# Orbit

![Orbit: an open-source AI desk companion](docs/images/orbit-header.gif)

[![Build and test](https://github.com/dinosaurmike/Orbit/actions/workflows/android.yml/badge.svg)](https://github.com/dinosaurmike/Orbit/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/dinosaurmike/Orbit)](https://github.com/dinosaurmike/Orbit/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

**An open-source AI desk companion. An old Android phone becomes its face.**

Orbit is a pair of glowing holographic eyes living on a phone on your desk. It watches you when
you're there, gets up to its own little things when you're not, and when you talk to it, it
talks back (Google's Gemini Live, with your own free key). It remembers you, has a hobby it
studies a bit each day, and grows into a friendship over weeks. Add a $70 pan/tilt neck and it
physically turns to look at you.

No subscription. No company servers. If this project vanished tomorrow, your Orbit would keep
working.

[![Watch Orbit in action on YouTube](docs/images/orbit-video.jpg)](https://youtu.be/iJuS2ayV5mY)

## How it works

```mermaid
flowchart LR
  phone["<b>Android phone</b><br/>Kotlin app<br/>eyes · face tracking<br/>wake word · memory"]
  gem["<b>Gemini Live API</b><br/>speech in, voice out,<br/>tool calls"]
  esp["<b>ESP32 neck</b><br/>Bluetooth LE peripheral"]
  servo["<b>Pan / tilt servos</b>"]
  desk["<b>Orbit Desk</b> (optional)<br/>on your computer<br/>screenshots · agent news"]
  agents["<b>Your coding agents</b><br/>Antigravity · Cursor · Codex<br/>Claude Code · scripts"]
  phone <-- "WebSocket: mic 16 kHz up, voice 24 kHz down" --> gem
  phone -- "BLE: M pan tilt, ~30/s" --> esp
  esp -- "eased PWM" --> servo
  agents -- "MCP · hooks · command line" --> desk
  phone <-- "home network: news, screenshots" --> desk
```

- **The phone does everything it can locally.** Face tracking (ML Kit), the wake word (a small model
  trained just for its name, run with ONNX Runtime; [how it was made](tools/wakeword/README.md)), the
  eyes, memory, timers and reminders all run on the phone. Camera images never leave it unless you ask Orbit
  to look at something.
- **Gemini Live is the voice.** Each conversation is one WebSocket to the Gemini Live API: microphone
  audio streams up at 16 kHz and Orbit's voice streams back at 24 kHz, so you can interrupt it. Gemini
  calls the app's tools to change its expression, set timers and reminders, check the weather
  (Open-Meteo), search the web, take a photo or turn to look at your screen.
- **The neck is a tiny Bluetooth LE peripheral.** The phone turns your face position into servo angles
  and sends short text lines (`M <pan> <tilt>`, about 30 a second while moving). The ESP32 eases each
  move (35% of the gap every 20 ms, at most 220°/s) and drives two hobby servos. Any BLE gadget that
  speaks the [neck protocol](docs/NECK_PROTOCOL.md) can be Orbit's body.
- **Your coding agents can reach it.** [Orbit Desk](desk/README.md), a small Python program on your
  computer, is an MCP server (and a command, and a local web endpoint), so any agent can tell you
  it's done or needs you. The phone keeps one long-poll request open to it, so news arrives
  instantly, and reports whether you're at your desk, so news waits until you're back.
- **No Orbit servers.** Your phone talks straight to Google with your own key; there is no backend to
  shut down.

## What it does

**Feels alive**
- Holographic eyes (drifting cyan/magenta fringes, glow, rainbow sheen, CRT scan lines), or a
  plain classic style. All adjustable, with a live preview, and shareable as a text code.
- Follows your face (on the phone; camera images never leave it), with tiny eye flicks like real eyes.
- Moods you can read: listening, thinking, talking, dozing, asleep (breathing, floating z's).
- Little habits: slow blinks, stretches, sneezes, hiccups, a double-take when you come back,
  jumping at a loud noise, glancing at movement, chasing a firefly, daydreaming about its hobby.
- Its own sounds, synthesized in code: a whoosh at start-up, chirps, chimes, a sleepy sigh.
- Smiles back when you smile; purrs when you stroke its eyes; waves back when you wave
  (and reacts to 👍 👎 ✌ 🤟, or goes quiet at a "shh" finger); bobs along to music.
- Birthday confetti, Christmas snow, a Halloween glow.
- The screen's edge glows a color when it matters: green for a timer, amber for a reminder,
  violet while you focus, blue when a coding agent is waiting for you, red when it isn't listening. A clear "offline" sign when the internet's down.

**Talks with you**
- Tap, or say **"Orbit"** / **"Orby"** (its own wake word model, on the phone, reacting the moment
  you finish its name), and it answers "Yes?" straight away. Interrupt it any time.
- Gemini picks expressions as it talks: happy arches, surprise, a nod, a wink…
- "What am I holding?" (front camera), "what's on my desk?" (looks down), and "what do you think of
  this?" (it **turns to your computer screen** and looks with its back camera, since it's facing
  you; nothing to install on the computer, or use the optional [Orbit Desk](desk/README.md) for
  crisp text). Only when you ask.
- Reminders and timers, shown as a ring draining around one eye; focus sessions ("help me focus
  for 25 minutes"); your calendar's day, with a heads-up ring before each event.
- Knows who's who: learns the faces of your household (on the phone) and greets each by name.
- "What did we do this week?": a little recap of your moments together.
- Weather when you ask ("will it rain later?", "what about Saturday?"): it says it once, with the
  high and low and roughly when, while its eyes zoom in to show an animated weather icon in one eye
  and the temperature in the other. It asks your town once and remembers it; °C or °F.
- Messages for your household: "tell Sarah dinner's ready", and it passes it on when it sees her
  (or she asks), then tells you she got it.
- Knows the time and can search the web.

**Works with your coding agents**
- When Antigravity, Cursor, Codex, Claude Code or any script on your computer finishes, gets stuck
  or needs your decision, Orbit looks at you and says so: "Codex is done: all tests pass."
