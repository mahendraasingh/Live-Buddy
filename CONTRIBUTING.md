# Contributing to Orbit

Thanks for wanting to make Orbit better! Expressions, habits, sounds, personalities, bodies,
translations, bug fixes and photos of your build are all welcome.

## Ground rules

- **Never commit an API key**, `local.properties`, a signing key (`*.jks`, `*.keystore`), or
  anything from `build/`.
- **Privacy first.** Orbit never sends camera, microphone or screen data anywhere unless the
  person asked (or switched on an opt-in feature that says so plainly). New features keep to that.
- **Character over features.** A small touch that makes Orbit feel alive beats a big feature
  that makes it feel like an app.
- **Write for people new to Android.** Comments say *why* in plain words. Settings text explains
  what something does and what it costs (battery, privacy, Gemini allowance).

## Getting set up

1. Install [Android Studio](https://developer.android.com/studio), open the project, let Gradle sync.
2. For testing, add `GEMINI_API_KEY=your_key` to `local.properties` (debug builds only).
3. Run on a real phone (USB debugging). The emulator works for eyes and settings but not
   really for camera tracking or audio.
4. Go through the relevant parts of [TEST_CHECKLIST.md](TEST_CHECKLIST.md) before a pull request.

## A tour of the code

All app code is in `app/src/main/java/com/example/companion2/`:

| File | What's in it |
|---|---|
| `MainActivity.kt` | Start-up, permissions, camera and face detection, movement noticing, sleep, doze, night, heat, reminders, greetings, nudges, first wake-up |
| `Face.kt` | The eyes' screen: moods, mood sounds, looking around, idle-move scheduler, start-up animation |
| `Expressions.kt` | **Every expression and idle move** (`MOVES`, `IDLE_MOVES`), as poses over time |
| `EyeDrawing.kt` | Drawing: classic and holographic eyes, scan lines, countdown ring, weather |
| `Sounds.kt` | Every sound, synthesized in code |
| `GeminiLive.kt` | The conversation: connection, instructions, tools (express, memory, look, reminders, screen…) |
| `Audio.kt` | Microphone and speaker, echo cancelling for interruptions |
| `WakeWord.kt` | Offline wake word (Vosk) |
| `InnerLife.kt` | Hobby homework and journal |
| `Neck.kt` | Where the head points, and the Bluetooth link to the neck |
| `DeskLink.kt` | Talking to Orbit Desk on a computer |
| `ScreenFinder.kt`, `GeminiText.kt` | Finding your screen; one-off Gemini text/photo questions |
| `Gestures.kt`, `People.kt`, `Models.kt` | Hand gestures and knowing who's who (MediaPipe, on the phone); model downloads |
| `DayCalendar.kt`, `MusicSense.kt` | Today's calendar; hearing the beat of music |
| `Weather.kt`, `Heat.kt` | Morning weather; phone temperature |
| `Settings.kt` / `SettingsScreen.kt` | Every option and the settings screen (side list of sections, shared look: `Choice`, `ChoiceRow`, `SwitchSetting`, `SettingTitle`) |
| `OrbitAudio.kt` | Built-in internet radio (SomaFM picks + Radio Browser) and soundscapes made on the phone |
| `SettingsPages.kt` | The five settings pages (Orbit, Eyes, Music, Privacy, Device) and `MoreOptions` groups |
| `MusicControl.kt`, `SpotifyConnect.kt` | Playing and controlling your music (Android media sessions; Spotify Web API with PKCE) |
| `Welcome.kt` | The first-time setup (every step skippable) |
| `BootStart.kt` | Appliance mode: opens Orbit when the phone turns on |
| `VoiceSamples.kt` | The voices, and hearing each one before choosing (Gemini text-to-speech, saved on the phone) |
