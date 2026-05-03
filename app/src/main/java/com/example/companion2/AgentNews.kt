package com.example.companion2

import android.util.Log
import kotlin.concurrent.thread

// News from coding agents and scripts on your computer ("the build finished", "I need your
// decision"), through Orbit Desk. Any agent can send it: through MCP (Antigravity, Cursor,
// Codex, Claude Code…), a command, or a local web request. See desk/README.md.
//
// Orbit keeps one request open to Orbit Desk ("anything new?"), which answers the moment news
// arrives. If you're at your desk, Orbit looks at you and says it; if you're away, it keeps it
// and tells you when it next sees you.
class AgentEvent(
    val id: Long,
    val kind: String,     // "done", "needs_input", "failed", "info", or "express" (a reaction only)
    val message: String,  // short, already cleaned up by Orbit Desk
    val source: String,   // who it's from, e.g. "Codex" (may be blank)
    val move: String      // for "express": which reaction
)

class AgentBatch(val events: List<AgentEvent>, val next: Long, val boot: String)

// News waiting to be told, and whether an agent is waiting on you (the eyes' edge glows blue)
object AgentNews {
    private val pending = mutableListOf<AgentEvent>()
    @Volatile var needsYouSince = 0L
    @Volatile var firstWaitingSince = 0L  // when the oldest news still waiting arrived

    fun add(event: AgentEvent) = synchronized(pending) {
        if (pending.isEmpty()) firstWaitingSince = System.currentTimeMillis()
        pending.add(event)
        if (pending.size > 20) pending.removeAt(0)
        if (event.kind == "needs_input") needsYouSince = System.currentTimeMillis()
    }

    fun count() = synchronized(pending) { pending.size }

    fun takeAll(): List<AgentEvent> = synchronized(pending) {
        pending.toList().also {
            pending.clear()
            needsYouSince = 0L
            firstWaitingSince = 0L
        }
    }

    fun needsYou() = needsYouSince != 0L

    // What Orbit says, in one or two short sentences
    fun spoken(news: List<AgentEvent>, away: Boolean): String {
        fun who(e: AgentEvent) = e.source.ifBlank { "Your agent" }
        fun one(e: AgentEvent, withMessage: Boolean): String {
            val m = if (withMessage) e.message.trim() else ""
            // Ends with the message's own ? or !, or a full stop
            val said = if (m.isEmpty() || m.last() in ".?!…") m else "$m."
            return when (e.kind) {
                "done" -> if (m.isNotEmpty()) "${who(e)} is done: $said" else "${who(e)} is done."
                "needs_input" -> if (m.isNotEmpty()) "${who(e)} needs you: $said" else "${who(e)} needs you."
                "failed" -> if (m.isNotEmpty()) "${who(e)} hit a problem: $said" else "${who(e)} hit a problem."
                else -> if (m.isNotEmpty()) "${who(e)} says: $said" else "News from ${who(e)}."
            }
        }
        if (news.size == 1) return (if (away) "While you were away: " else "") + one(news[0], true)
        // Several: what matters most first, without the details (except one that needs you)
        val order = listOf("needs_input", "failed", "done", "info")
