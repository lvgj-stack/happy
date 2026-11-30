package com.slopus.happy.chat

import androidx.compose.runtime.Immutable
import com.slopus.happy.R
import com.slopus.happy.chat.tools.KnownTools
import com.slopus.happy.chat.tools.ToolCategory
import com.slopus.happy.chat.tools.ToolText
import com.slopus.happy.chat.tools.isInteractiveQuestionToolName
import com.slopus.happy.chat.tools.terminalToolCommand
import com.slopus.happy.chat.tools.toolSummaryCategory

// How a turn's steps read, after Orca's native chat (src/shared/native-chat
// in stablyai/orca): back-to-back tool calls fold into one "work run" that
// reads as a sentence ("Read 3 files, ran 2 commands"), and a thought is one
// line ("Thought for 12s"). The Orca piece each function follows is named on
// it. Everything here is pure; the chat list draws what it returns.

/** The kind of work a call does, for a run's sentence and glyph (Orca: nativeChatToolCategory). */
enum class RunCategory { Read, Search, Command, Edit, Web, Agent, Todo, Mcp, Other }

private val WEB_SEARCH_TOOLS = setOf("WebSearch", "web_search", "google_web_search")
private val TODO_TOOLS = setOf("TodoWrite", "update_plan")
private val AGENT_TOOLS = setOf("Task", "Agent")
/** Calls that ask the person something keep their own card (Orca: isNativeChatAskCall). */
private val ASK_TOOLS = setOf("ExitPlanMode", "exit_plan_mode")

fun runCategory(name: String): RunCategory = when {
    name.startsWith("mcp__") -> RunCategory.Mcp
    name in TODO_TOOLS -> RunCategory.Todo
    name in AGENT_TOOLS -> RunCategory.Agent
    name in WEB_SEARCH_TOOLS || name.endsWith("_web_search") -> RunCategory.Web
    else -> when (toolSummaryCategory(name)) {
        ToolCategory.Terminal -> RunCategory.Command
        ToolCategory.Edit -> RunCategory.Edit
        ToolCategory.Read -> RunCategory.Read
        ToolCategory.Search -> RunCategory.Search
        ToolCategory.Web -> RunCategory.Web
        ToolCategory.Task, ToolCategory.Other -> RunCategory.Other
    }
}

/** What a row adds to a work run (Orca: nativeChatWorkRunMember). */
enum class RunMember { Tool, Thought }

/**
 * A call joins a run unless it has to be seen on its own: a sent picture, a
 * question or plan to answer, a permission still waiting, a sub-agent (its
 * card lists its own steps), or a tool the chat never draws. A thought always
 * joins: the relay sends it whole. Anything else (the person, prose, an
 * event) ends the run.
 */
fun runMember(row: ChatRow): RunMember? = when (row) {
    is ChatRow.Thinking -> RunMember.Thought
    is ChatRow.Tool -> {
        val message = row.message
        val tool = message.tool
        when {
            tool.name == "file" -> null
            isInteractiveQuestionToolName(tool.name) || tool.name in ASK_TOOLS -> null
            tool.permission?.status == PermissionStatus.Pending -> null
            tool.name in AGENT_TOOLS || message.children.isNotEmpty() -> null
            KnownTools[tool.name]?.hidden == true -> null
            else -> RunMember.Tool
        }
    }
    else -> null
}

/**
 * The runs among [members] (in reading order), as index ranges: at least two
 * members and at least one call, so a lone call keeps its own row and a
 * thought alone stays a thought (Orca: nativeChatWorkRunSpans).
 */
fun runSpans(members: List<RunMember?>): List<IntRange> {
    val spans = ArrayList<IntRange>()
    var start = -1
    var hasCall = false
    fun close(end: Int) {
        if (start >= 0 && end - start >= 1 && hasCall) spans += start..end
        start = -1
        hasCall = false
    }
    members.forEachIndexed { i, member ->
        if (member == null) {
            close(i - 1)
            return@forEachIndexed
        }
        if (start < 0) start = i
        if (member == RunMember.Tool) hasCall = true
    }
    close(members.size - 1)
    return spans
}

/**
 * One run of work: [rows] in reading order (calls and thoughts), keyed by its
 * oldest row, which stays put while newer steps join. [live]: a call in it
 * runs, or the agent is working and nothing came after it.
 */
@Immutable
data class WorkRun(val key: String, val rows: List<ChatRow>, val live: Boolean) {
    val calls: List<ToolCall> get() = rows.mapNotNull { (it as? ChatRow.Tool)?.message?.tool }

    /** Calls that ended in an error, not counting ones the person turned down. */
    val failed: Int get() = calls.count { it.state == ToolState.Error && it.permission?.status.let { s -> s != PermissionStatus.Denied && s != PermissionStatus.Canceled } }

    /** The categories, one glyph when they agree (Orca: a mixed run shows a wrench). */
    val category: RunCategory? get() = calls.map { runCategory(it.name) }.distinct().singleOrNull()
}

/**
 * The chat list's items with work runs folded in, newest first like
 * [chatListItems]. A run never crosses a work group's header. Folded, a run
 * is its [ChatListItem.Run] line; [expanded] lists its rows under it (newest
 * first: the rows, then the line above them). [working]: the agent is busy,
 * so the newest run is live.
 */
fun withWorkRuns(items: List<ChatListItem>, expanded: (String) -> Boolean, working: Boolean): List<ChatListItem> {
    if (items.none { it is ChatListItem.Row && runMember(it.row) != null }) return items
    val out = ArrayList<ChatListItem>(items.size)
    var i = 0
    while (i < items.size) {
        if (items[i] !is ChatListItem.Row) {
            out += items[i++]
            continue
        }
        // A stretch of plain rows, newest first; spans are found in reading order.
        var end = i
        while (end < items.size && items[end] is ChatListItem.Row) end++
        val newestFirst = (i until end).map { (items[it] as ChatListItem.Row).row }
        val reading = newestFirst.asReversed()
        val spans = runSpans(reading.map(::runMember))
        if (spans.isEmpty()) {
            newestFirst.forEach { out += ChatListItem.Row(it) }
        } else {
            // Rebuild in reading order, then reverse back to newest first.
            val built = ArrayList<ChatListItem>()
            var r = 0
            for (span in spans) {
                while (r < span.first) built += ChatListItem.Row(reading[r++])
                val rows = reading.subList(span.first, span.last + 1).toList()
                val trailing = i == 0 && span.last == reading.lastIndex
                val live = rows.any { (it as? ChatRow.Tool)?.message?.tool?.state == ToolState.Running } || (working && trailing)
                val run = WorkRun("run-${rows.first().key}", rows, live)
                built += ChatListItem.Run(run)
                if (expanded(run.key)) rows.forEach { built += ChatListItem.Row(it) }
                r = span.last + 1
            }
            while (r < reading.size) built += ChatListItem.Row(reading[r++])
            out += built.asReversed()
        }
        i = end
    }
    return out
}

/**
 * The line a run reads as (Orca: nativeChatToolRunSentence): its categories
 * counted in the order first used, past tense once settled ("Read 3 files,
 * ran 2 commands"), present while [live] ("Running 2 commands"). A settled
 * run of one shell call is the command itself.
 */
fun runSentence(calls: List<ToolCall>, live: Boolean, text: ToolText): String {
    if (calls.isEmpty()) return ""
    if (!live && calls.size == 1 && runCategory(calls[0].name) == RunCategory.Command) {
        terminalToolCommand(calls[0].name, calls[0].input)?.lineSequence()?.firstOrNull()?.trim()?.ifEmpty { null }?.let { return it }
    }
    val counts = LinkedHashMap<RunCategory, Int>()
    for (call in calls) counts.merge(runCategory(call.name), 1, Int::plus)
    val separator = text.string(R.string.run_clause_separator)
    return counts.entries.mapIndexed { i, (category, n) ->
        val clause = runClause(category, n, live, text)
        // Later clauses carry on the sentence: lowercase their first letter (no-op where there is no case).
        if (i == 0) clause else clause.replaceFirstChar { it.lowercaseChar() }
    }.joinToString(separator)
}

private fun runClause(category: RunCategory, n: Int, live: Boolean, text: ToolText): String = when (category) {
    RunCategory.Todo -> text.string(if (live) R.string.run_updating_plan else R.string.run_updated_plan)
    else -> text.plural(
        when (category) {
            RunCategory.Read -> if (live) R.plurals.run_reading_files else R.plurals.run_read_files
            RunCategory.Search -> if (live) R.plurals.run_searching else R.plurals.run_searched
            RunCategory.Command -> if (live) R.plurals.run_running_commands else R.plurals.run_ran_commands
            RunCategory.Edit -> if (live) R.plurals.run_editing_files else R.plurals.run_edited_files
            RunCategory.Web -> if (live) R.plurals.run_searching_web else R.plurals.run_searched_web
            RunCategory.Agent -> if (live) R.plurals.run_running_agents else R.plurals.run_ran_agents
            RunCategory.Mcp -> if (live) R.plurals.run_calling_mcp else R.plurals.run_called_mcp
            else -> if (live) R.plurals.run_using_tools else R.plurals.run_used_tools
        },
        n,
        n,
    )
}

/**
 * How long each thought took, by row key, from [rows] newest first: from the
 * end of the step before it (a call's result, else when that step arrived)
 * to when the thought came in. A thought with nothing before it has none
 * (Orca: completedAt − timestamp; the relay sends a thought whole, once done).
 */
fun thoughtDurations(rows: List<ChatRow>): Map<String, Long> {
    var out: HashMap<String, Long>? = null
    rows.forEachIndexed { i, row ->
        if (row !is ChatRow.Thinking) return@forEachIndexed
        val before = rows.getOrNull(i + 1) ?: return@forEachIndexed
        val beforeEnd = (before as? ChatRow.Tool)?.message?.tool?.completedAt ?: before.message.createdAt
        val took = row.message.createdAt - beforeEnd
        if (took >= 0) (out ?: HashMap<String, Long>().also { out = it })[row.key] = took
    }
    return out ?: emptyMap()
}

/** A thought's text without the reducer's italic wrapper ("*…*"). */
fun thoughtText(message: ChatMessage.AgentText): String = message.text.trim().removeSurrounding("*").trim()

/** How a turn ended, from its `turn-end` (session protocol): only what differs from finishing is kept. */
enum class TurnOutcome { Cancelled, Failed;

    companion object {
        fun of(status: String?): TurnOutcome? = when (status) {
            "cancelled" -> Cancelled
            "failed" -> Failed
            else -> null
        }
    }
}

/**
 * How long a finished call took, shown at its row's end (Orca's tool line):
 * from its start (or its approval) to its result, a second or more. None
 * while it runs or waits, nor for a call the person turned down, whose end
 * is when the refusal was read rather than when work stopped.
 */
fun toolTook(tool: ToolCall): Long? {
    if (tool.state == ToolState.Running) return null
    when (tool.permission?.status) {
        PermissionStatus.Pending, PermissionStatus.Denied, PermissionStatus.Canceled -> return null
        else -> Unit
    }
    val end = tool.completedAt ?: return null
    return (end - (tool.startedAt ?: tool.createdAt)).takeIf { it >= 1_000 }
}

/** [toolTook] as the row says it: "3.2s" under a minute (as the running clock reads), else "2m5s". */
fun formatToolTook(ms: Long): String = if (ms < 60_000) "%.1fs".format(ms / 1000.0) else formatWorkDuration(ms)
