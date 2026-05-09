# Changelog

## 0.1.2 (2026-11-12)

- Fixed: 0.1.1 stopped every time it opened. GLaDOS mode checked its setting before the settings
  were loaded. A new test now checks that start-up never uses a part before it's ready.
- If Orbit ever stops unexpectedly, Settings → Device shows "Orbit stopped unexpectedly" with a
  Copy report button (where in the code it stopped; nothing about you), even for a crash while
  starting.

## 0.1.1 (2026-11-12)

- GLaDOS mode (Settings → Device): hang Orbit upside down from a shelf or the ceiling. The eyes and
  cameras turn the right way up, the neck's turn and tilt swap to match, and Find my screen looks
  down first (hanging, your screen is below it). See neck/NECK_SETUP.md.
- Orbit Desk: agents can send any language and emoji. On Windows, a message with an emoji
  ("Build ✅") could stop the MCP and hook commands, or crash the window's log line; text from
  agents is now read as UTF-8, and anything the window can't show prints as "?". Saving the
  settings file is also safe when two phones pair at once, and retries if Windows briefly has the
  file open.
- "What just happened?": Settings → Privacy → Recent conversations, in detail. The last 10
  conversations: why each one started (its name, a tap, an arrival hello), what it heard and said,
  which tools it used and with what, photos it looked at, and how it ended. Kept on the phone;
  copy one to share when something odd happens.
- Connect early: when you start talking while facing it, it connects to Google straight away, so
  "Orby, …" gets an answer sooner. Nothing is sent unless you say its name; otherwise the
  connection closes after 4 seconds (at most one early connection every 20 seconds).
- Teach it your voice (Settings → Orbit): say its name 10 times and it learns how sure its ear
  should be for you (never below a safe floor). Shows "before: 6 of 10, now: 10 of 10".
- Update notices: once a day it checks GitHub for a newer version and shows a card in Settings →
  Device.
- Your Gemini key is now sealed with Android's Keystore (moved automatically).
- One-step releases: GitHub Actions → Release → type the version. It raises the version number,
  builds and signs the APK, and publishes the release with notes from this changelog.
- Android Lint now fails the build on any warning; the existing warnings are fixed.
- Orbit Desk is now paired once and encrypted. Before, the pairing code went over your Wi-Fi with
  every request, and screen pictures and agent news went unencrypted. Now Orbit pairs once (tap
  **Pair**; a key exchange checked with the code), then signs each request and the computer
  encrypts what it sends back (AES-256-GCM). Copied requests and seen codes are useless to anyone
  else on the network. Pair on a home network you trust: someone actively intercepting at the
  moment you pair could still work out the code. Orbit Desk needs the `cryptography` add-on
  (`requirements.txt`); the agent commands don't. Update both: an older phone or computer says
  what to update.
- Fixed: it once announced "I only speak English unless prompted" when someone walked in. The
  arrival hello opens a conversation, a noise sounded like another language, and Gemini said its
  rule out loud. Its rules are now silent (it never mentions them or explains them unless you ask
  how it works), it only answers speech clearly said to it (not footsteps, a TV, or people talking
  among themselves), and after an arrival hello it stays quiet until you speak to it.
- Smooth wake-up: hearing its name no longer makes the eyes stutter. Two things used to happen in
  the same instant: the phone switched into call mode on the thread that draws the eyes (a slow
  system call that froze them for a moment), and a quick "wake" flash fought the switch to the
  listening look. Now call mode switches on the sound thread, the eyes stay calm while it
  connects, then glide from idle into listening over half a second (slow start, soft landing),
  with the head lifting slightly in step. A tap still makes the eyes attentive straight away.
- Say it all in one go: "Orby, what time is it?" From the moment it hears its name, everything
  you say is kept and passed to Gemini as soon as it's connected (before, the first second or so
  was thrown away). It only says "Yes?" if you pause after its name; if you carry straight on, it
  just listens. No greeting either: it answers what you asked. The eyes still react the instant
  it hears its name. (Tested: the fast ear still catches 95% of names said with a request
  straight after, about 66 ms after the name ends.)
- Quick replies are "Yes?", "Mm-hm?" and "I'm listening." ("What's up?" and "Hey!" sounded like
  a greeting cutting in.)
- Fixed: it sometimes said its own expression out loud ("happy face") after making one. Its
  instructions now say expressions are silent body language, and that tools work silently.
- Fixed: Orbit could describe things it hadn't seen (asked "what's on my desk?", it made things
  up). Photos were sent to Gemini as live video, a separate stream with no guarantee it arrives
  before Gemini answers, so Gemini sometimes answered without the photo. Now each photo goes into
  the conversation itself, in order, before Gemini is told the look is done. Looks also use a real
  photo from the camera instead of a small 640×480 face-tracking frame.
- Truthful, always: Orbit's instructions now put honesty above being helpful or playful. It never
  guesses, invents or fills in gaps; when it can't see, can't read or doesn't know, it says so,
  warmly ("I can't quite tell. Can you give me some clues?"). It says a quick "let me have a
  look…" while it takes a photo, so you know something's happening.
  Every photo and screenshot comes with the same rule, and if a look fails it's told to say it
  can't see rather than describe anything. "Find my screen" only picks a photo that clearly shows
  a screen.
- Works with your coding agents. When Antigravity, Cursor, Codex, Claude Code or any script on the
