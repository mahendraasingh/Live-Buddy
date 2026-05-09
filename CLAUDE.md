# Orbit: guide for contributors and AI coding assistants

Orbit is an open-source AI desk companion. An old Android phone is the face and the brain: it shows
animated holographic eyes, talks through Google's Gemini Live API, and can sit on a small pan/tilt
servo neck (two servos and an ESP32 over Bluetooth Low Energy) so it can look at you and act out
its moods. It is a friendly character and a natural way to talk to AI, not a task robot.

* Goal: a polished, working proof of concept, published as open source (MIT). Not a product.
* Budget: free to run on Gemini's free tier; paid tiers are optional.
* Created by Mike Warren ([dinosaurmike](https://github.com/dinosaurmike)).

## Ground rules

* **Never put a Gemini API key in source code or commit it.** It lives in `local.properties`
  (git-ignored) as `GEMINI_API_KEY`, compiled into **debug builds only**; release builds get an
  empty string and users paste their own key in Settings.
* The product is called **Orbit** everywhere people can see (nickname "Orby"). The Kotlin package
  `com.example.companion2`, the Gradle namespace and the SharedPreferences file
  `companion_settings` keep their original names: renaming them would lose users' settings.
* Prefer small, readable changes that match the surrounding code: plain-language comments that say
  *why*, settings through the `Settings` class, UI built from the shared settings components.
* Separate verified facts from assumptions, especially for hardware and third-party APIs. Mark
  anything not yet tested on a device in `TEST_CHECKLIST.md`.
* Soft, pleasant sounds only; nothing that stays static on screen for long (OLED burn-in).

## Repository layout

```
app/src/main/java/com/example/companion2/   the Android app (Kotlin, Jetpack Compose)
app/src/main/assets/orbit_neck.bin          neck firmware shipped inside the app (Bluetooth updates)
neck/orbit_neck/orbit_neck.ino              ESP32 neck firmware (Arduino)
neck/NECK_SETUP.md, neck/ENCLOSURE.md       parts, wiring, flashing, enclosure notes
desk/                                       Orbit Desk: optional Python helper for screen pictures
docs/                                       build guide, privacy, neck protocol, launch kit, appliance mode
TEST_CHECKLIST.md                           everything built but not yet tested on a device
```

### App source files

| File | What it holds |
|---|---|
| `MainActivity.kt` | Activity, permissions, camera + ML Kit face detection, sleep/doze, greetings, reminders loop, tool routing (`voiceCommand`, `musicTool`), message delivery |
| `Settings.kt` | Constants and the `Settings` class (every option, Compose-state backed, SharedPreferences) |
| `Face.kt` | `Mood`, `FaceTracker`, the `Face` composable (moods, expressions, looking, weather zoom view, hints) and the start-up `Intro` |
| `EyeDrawing.kt` | Eye drawing (holographic and classic), weather icons and tints, state border, music bars, small corner icons |
| `Expressions.kt` | Every expression and idle move as data (`Pose`, `MOVES`, `IDLE_MOVES`), read by both the eyes and the neck |
| `GeminiLive.kt` | The conversation: WebSocket, setup, system instructions, function tools, transcripts, diary, reconnects |
| `GeminiText.kt` | One-off Gemini text/photo requests (model picking, `ask`, `askAboutPhotos`) |
| `Audio.kt` | `Microphone` (16 kHz, echo cancelling) and `Speaker` (24 kHz, call mode for interrupting) |
| `WakeWord.kt` | Offline wake word with Vosk (model downloaded on first use) |
| `VoiceDirection.kt` | Stereo voice direction (GCC-PHAT); currently a test in Settings |
| `Neck.kt` | `Neck` (where the head points: watching, scanning, gestures) and `NeckLink` (BLE, firmware updates) |
| `Sounds.kt` | All sounds, synthesized at start-up |
| `Weather.kt` | Open-Meteo forecasts in words and in the eyes |
| `MusicControl.kt`, `OrbitAudio.kt`, `MusicSense.kt` | Music apps via media sessions, built-in radio + soundscapes, beat detection |
| `SpotifyConnect.kt` | Optional Spotify Web API control (dormant: no UI) |
| `People.kt`, `Gestures.kt`, `Models.kt` | On-device MediaPipe face fingerprints and hand gestures, model downloads |
| `InnerLife.kt` | Its hobby: a daily "homework" request and journal |
| `DayCalendar.kt` | Today's calendar events |
| `ScreenFinder.kt`, `DeskLink.kt` | Finding and looking at the computer screen (camera + neck, or Orbit Desk) |
| `Heat.kt` | Thermal watchdog |
| `SettingsScreen.kt`, `SettingsPages.kt` | Settings UI (Orbit, Eyes, Music, Privacy, Device), shared components, neck settings |
| `Welcome.kt`, `VoiceSamples.kt`, `BootStart.kt` | First-run setup, voice previews, start on boot |

## How it works

### Eyes and moods
* Two rings on a Compose `Canvas` (offscreen layer), landscape, full screen, keep-screen-on.
  Holographic style (white core, drifting cyan/magenta fringes, glow, rainbow sheen, glint, trail,
  optional CRT scan lines with whole-pixel spacing) or classic.
* `Mood`: IDLE, LISTENING, HEARING, THINKING, SPEAKING, DOZING, ASLEEP. A 30 Hz mood loop sets
  goals; a per-frame loop eases toward them with `easing(rate, frameMs)` so motion is identical at
  60 or 120 Hz. Looking follows a calm spring (`LOOK_SPRING`/`LOOK_DAMPING`).
* Sleeping and dozing eyes are closed, upward-arched slits; closing flattens the lids to a line and
  swaps to the arch at the flattest moment. A drowsy wind-down (slow blinks, a yawn) precedes dozing.
* Expressions and idle moves live in `Expressions.kt` (`MOVES`, `IDLE_MOVES`), including rare silly
  ones (glitch, blink game, dizzy, boing).
* Information in the eyes: a countdown ring for the next reminder; a coloured glow around the
  screen edge only when it means something (red not listening, violet focus, green timer, amber
  upcoming); the weather **zoom view** (both eyes grow and centre: an animated colour icon in one,
  the temperature with the red high and blue low in the other); corner icons for offline, thinking
  and music playing; tap hints stacked large on the left, fading after 6 s.
