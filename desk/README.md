# Orbit Desk (optional)

A tiny program for your computer that connects it to Orbit. It does two things:

1. **Screen pictures.** Orbit can look at your screen when you ask ("what do you think of
   this?", "can you help with this error?") and gets a real screenshot instead of a photo from
   its camera, so text is crisp. Orbit only looks when you ask; every look is listed in the
   Orbit Desk window, and you can pause sharing any time.
2. **News from your coding agents.** When a coding agent or a script on this computer finishes,
   gets stuck or needs your decision, Orbit looks at you and tells you, in its own voice. If
   you're away from your desk, it tells you when it sees you come back. It works with **any**
   agent: through MCP (Antigravity, Cursor, Codex, Claude Code, VS Code, Gemini CLI…), a
   command, or a local web request. [Set it up below.](#coding-agents)

Everything stays on your home network until Orbit sends something to Gemini (a screen picture
you asked about, or the few words of news it speaks). Orbit pairs with the computer once, using a
6-digit code; after that only your phone can ask, and what the computer sends it is encrypted.

## Set up (once)

1. **Install Python 3** (free) from <https://www.python.org/downloads/>.
   On Windows, tick **"Add python.exe to PATH"** on the first installer screen.
2. Download this `desk` folder (or the whole Orbit project) to the computer.
3. **Start it:**
   - **Windows:** double-click `run_orbit_desk.bat`.
   - **Mac / Linux:** open a terminal in this folder and run
     `pip3 install -r requirements.txt` then `python3 orbit_desk.py`.
     (`requirements.txt` installs three add-ons: `mss` and `pillow` take the screen picture,
     `cryptography` does the pairing and encryption.)
     (Mac: the first time, allow **Screen Recording** for Terminal in System Settings →
     Privacy & Security.)
4. **Windows Firewall** may ask whether Python can use the network: allow it on
   **Private networks** (your home Wi-Fi). Without this the phone can't reach it.
5. The window shows the computer's name, its address and a **6-digit pairing code**.
6. **On Orbit:** long-press the eyes → **Device** → **Looking at your computer screen** →
   switch on **Orbit Desk on my computer** → **Find my computer** → tap your computer → type the
   pairing code → **Pair**. You should see **✓ Paired with (your computer)**, and the window
   lists the new pairing. You only pair once: after that the code isn't needed or sent. Tap
   **Test** to check: **✓ Connected to (your computer)**. Pair at home, on your own Wi-Fi
   (see [Privacy and security](#privacy-and-security)).
7. Ask Orbit: *"What do you think of what's on my screen?"* Or, on the computer, try the agent
   news: `python orbit_desk.py notify done "Hello from my computer"` (Windows: `py` instead of
   `python`).

## Coding agents

Agents reach Orbit through Orbit Desk, so **Orbit Desk must be running** (step 3 above). Pick
whichever way your tools support; you can use several.

Below, `/path/to/orbit_desk.py` means wherever you put this folder, for example
`C:\Users\you\Orbit\desk\orbit_desk.py` on Windows (in JSON, write each `\` as `\\`), or
`/Users/you/Orbit/desk/orbit_desk.py` on a Mac. On Windows, use `py` where it says `python`.

### MCP: works with almost every agent

Orbit Desk includes an MCP server. Agents start it themselves; it gives them three tools:

| Tool | What the agent can do |
|---|---|
| `orbit_notify` | Tell you something: `done`, `needs_input`, `failed` or `info`, with a short message. Orbit looks at you, reacts, and says it (or tells you when you're back). |
| `orbit_status` | Check whether you're at your desk, and whether Orbit is asleep, in a conversation or in focus mode, before deciding to wait. |
| `orbit_express` | A reaction without words: `nod`, `celebrate`, `happy`… |

**Antigravity, Cursor, Gemini CLI, Claude Desktop and most others** use the same settings
shape. Add this to their MCP settings (Antigravity: Agent panel → … → MCP Servers → Manage →
View raw config; Cursor: `~/.cursor/mcp.json`; Gemini CLI: `~/.gemini/settings.json`):

```json
{
  "mcpServers": {
    "orbit": {
      "command": "python",
      "args": ["/path/to/orbit_desk.py", "mcp", "--source", "Antigravity"]
    }
  }
}
```

`--source` is the name Orbit says ("Antigravity is done…"); change it per tool.

**Codex (OpenAI)**: in `~/.codex/config.toml`:

```toml
[mcp_servers.orbit]
command = "python"
args = ["/path/to/orbit_desk.py", "mcp", "--source", "Codex"]
```

**VS Code (Copilot agent mode)**: in `.vscode/mcp.json`:

```json
{ "servers": { "orbit": { "type": "stdio", "command": "python",
  "args": ["/path/to/orbit_desk.py", "mcp", "--source", "Copilot"] } } }
```

**Claude Code**: `claude mcp add orbit -- python /path/to/orbit_desk.py mcp --source "Claude Code"`

**Then tell the agent when to use it.** Agents call tools when they think it helps; one line in
your project's rules file makes it dependable. Add this to `AGENTS.md` (Codex, Cursor, and many
others read it), `GEMINI.md`, `CLAUDE.md` or your Antigravity rules:

> When you finish a task that took more than a minute, or you're blocked waiting for my
> decision, call `orbit_notify` with a short spoken-friendly message (under 15 words, no code).

### Automatic: hooks that fire every time

Some agents can run a command at fixed moments, which is more reliable than asking the model.
Orbit Desk's `hook` command reads what the agent passes in and never changes what the agent
does (it prints nothing and always succeeds, even if Orbit Desk isn't running).

**Codex**: in `~/.codex/config.toml` (Codex runs it when a turn finishes):

```toml
notify = ["python", "/path/to/orbit_desk.py", "hook", "--source", "Codex"]
```

**Claude Code**: in `~/.claude/settings.json`: `Stop` = finished, `Notification` = it needs
your permission or has been waiting for you:

```json
{
  "hooks": {
    "Stop": [{ "hooks": [{ "type": "command",
      "command": "python /path/to/orbit_desk.py hook --source \"Claude Code\"" }] }],
    "Notification": [{ "hooks": [{ "type": "command",
      "command": "python /path/to/orbit_desk.py hook --source \"Claude Code\"" }] }]
  }
}
```

**Other agents with hooks** (Cursor, Gemini CLI, Windsurf…): point their "agent stopped" or
"task finished" hook at the same command. It understands their JSON when the event name
contains stop, finish, complete or done; for anything else, use the plain command below.

### From any script or terminal

```sh
python orbit_desk.py notify done "Build finished"
python orbit_desk.py notify needs_input "Which database should I use?" --source Codex
python orbit_desk.py notify failed "Deploy failed"
python orbit_desk.py express celebrate
python orbit_desk.py status
```

For example, after a long job: `make release && python orbit_desk.py notify done "Release built" || python orbit_desk.py notify failed "Release build failed"`.

### From anything else: a local web request

```sh
curl -X POST http://127.0.0.1:47800/agent/notify -H "X-Orbit-Agent: 1" \
     -H "Content-Type: application/json" \
     -d '{"kind": "done", "message": "Tests pass", "source": "My script"}'
```

### What Orbit does with the news

| Kind | Orbit | Out loud |
|---|---|---|
| `done` | A happy look and a twinkle | "Codex is done: all tests pass." |
| `needs_input` | An alert look and a chime; the eyes' edge **glows blue** until it has told you | "Cursor needs you: which database should I use?" |
| `failed` | A worried look | "Antigravity hit a problem: the deploy failed." |
| `info` | A perk | "Your agent says: …" |

- **Away from your desk?** It keeps the news and tells you when it sees you come back ("While
  you were away: Codex is done. Cursor needs you.").
- **In a conversation, or asleep?** It waits until it's done or awake.
- **Focus session?** Finished and FYI news is shown quietly; "needs you" and problems still speak.
- **Saying it out loud** can be switched off on Orbit (Settings → Device → Looking at your computer screen), leaving just the look and
  the sound.

## While it runs

| Type in the window, then Enter | Does |
|---|---|
| `p` | Pause / resume screen sharing (Orbit gets "sharing is paused") |
| `a` | Mute / unmute agents (they're told "agents are muted") |
| `q` | Quit |

Each look at your screen and each piece of agent news is listed in the window.

Options: `--monitor 2` shares your second screen (`--monitor 0` = all screens together);
`--new-code` makes a new pairing code (phones already paired keep working); `--unpair` forgets
