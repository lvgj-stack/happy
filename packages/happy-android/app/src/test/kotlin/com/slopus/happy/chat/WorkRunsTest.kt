package com.slopus.happy.chat

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slopus.happy.chat.tools.ToolText
import com.slopus.happy.text.plural
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Orca's work runs over the relay chat's rows: which rows join a run, where
 * runs start and end (two members, one call), how a run reads in both
 * tenses, how it folds into the list newest first, and how long a thought took.
 */
@RunWith(AndroidJUnit4::class)
class WorkRunsTest {
    private val resources = ApplicationProvider.getApplicationContext<android.content.Context>().resources
    private val text = object : ToolText {
        override fun string(id: Int, vararg args: Any) = resources.getString(id, *args)
        override fun plural(id: Int, count: Int, vararg args: Any) = resources.plural(id, count, *args)
    }

    private fun call(
        name: String,
        input: String? = null,
        state: ToolState = ToolState.Completed,
        at: Long = 0,
        completedAt: Long? = null,
        permission: PermissionStatus? = null,
    ) = ToolCall(
        name = name, state = state, input = input?.let(Json::parseToJsonElement), createdAt = at, completedAt = completedAt,
        permission = permission?.let { ToolPermission("p", it) },
    )

    private fun tool(id: String, at: Long, name: String = "Read", state: ToolState = ToolState.Completed, completedAt: Long? = null, permission: PermissionStatus? = null) =
        ChatRow.Tool(ChatMessage.ToolCallMessage(id, at, call(name, state = state, at = at, completedAt = completedAt, permission = permission)))

    private fun thought(id: String, at: Long, words: String = "*hmm*") =
        ChatReduction.buildRow(ChatMessage.AgentText(id, at, words, isThinking = true), true) as ChatRow.Thinking

    private fun text(id: String, at: Long) = ChatRow.AgentText(ChatMessage.AgentText(id, at, "a"), emptyList())

    private fun user(id: String, at: Long) = ChatRow.User(ChatMessage.UserText(id, null, at, "q"), UserDisplay.Text("q", emptyList()))

    private fun rows(vararg rows: ChatRow) = rows.map { ChatListItem.Row(it) }

    private fun keys(items: List<ChatListItem>) = items.map { it.key }

    @Test fun categoriesFollowOrca() {
        assertEquals(RunCategory.Read, runCategory("Read"))
        assertEquals(RunCategory.Search, runCategory("Grep"))
        assertEquals(RunCategory.Command, runCategory("Bash"))
        assertEquals(RunCategory.Command, runCategory("CodexBash"))
        assertEquals(RunCategory.Edit, runCategory("apply_patch"))
        assertEquals(RunCategory.Web, runCategory("WebSearch"))
        assertEquals(RunCategory.Web, runCategory("WebFetch"))
        assertEquals(RunCategory.Agent, runCategory("Task"))
        assertEquals(RunCategory.Todo, runCategory("TodoWrite"))
        assertEquals(RunCategory.Mcp, runCategory("mcp__linear__create_issue"))
        assertEquals(RunCategory.Other, runCategory("something_new"))
    }

    @Test fun callsAndThoughtsJoinWhatMustBeSeenStandsAlone() {
        assertEquals(RunMember.Tool, runMember(tool("t", 0)))
        assertEquals(RunMember.Thought, runMember(thought("th", 0)))
        assertNull("prose ends a run", runMember(text("a", 0)))
        assertNull("the person ends a run", runMember(user("u", 0)))
        assertNull("a waiting permission keeps its card", runMember(tool("t", 0, name = "Bash", permission = PermissionStatus.Pending)))
        assertEquals("an answered one joins", RunMember.Tool, runMember(tool("t", 0, name = "Bash", permission = PermissionStatus.Approved)))
        assertNull(runMember(tool("t", 0, name = "AskUserQuestion")))
        assertNull(runMember(tool("t", 0, name = "ExitPlanMode")))
        assertNull(runMember(tool("t", 0, name = "file")))
        assertNull("a sub-agent lists its own steps", runMember(tool("t", 0, name = "Task")))
    }

    @Test fun aRunIsTwoMembersWithACall() {
        val t = RunMember.Tool
        val th = RunMember.Thought
        assertEquals(listOf(0..1), runSpans(listOf(t, t)))
        assertEquals("a lone call keeps its row", emptyList<IntRange>(), runSpans(listOf(t, null, t)))
        assertEquals("thoughts alone are not a run", emptyList<IntRange>(), runSpans(listOf(th, th)))
        assertEquals(listOf(0..2, 4..5), runSpans(listOf(th, t, t, null, t, th)))
    }

    @Test fun aSettledRunReadsInThePastTense() {
        val calls = listOf(call("Read"), call("Read"), call("Bash", """{"command":"ls"}"""), call("Read"), call("Edit"))
        assertEquals("Read 3 files, ran 1 command, edited 1 file", runSentence(calls, live = false, text))
        assertEquals("Searched 1 time", runSentence(listOf(call("Grep")), live = false, text))
        assertEquals("Updated the plan, used 2 tools", runSentence(listOf(call("TodoWrite"), call("x_tool"), call("y_tool")), live = false, text))
    }

    @Test fun aLiveRunReadsInThePresentTense() {
        val calls = listOf(call("Bash", """{"command":"ls"}"""), call("Bash", """{"command":"pwd"}"""), call("Grep"))
        assertEquals("Running 2 commands, running 1 search", runSentence(calls, live = true, text))
    }

    @Test fun aSettledRunOfOneCommandIsTheCommand() {
        assertEquals("git status", runSentence(listOf(call("Bash", """{"command":"git status\ngit log"}""")), live = false, text))
        assertEquals("Running 1 command", runSentence(listOf(call("Bash", """{"command":"git status"}""")), live = true, text))
    }

    @Test fun failuresCountButRefusalsDoNot() {
        val run = WorkRun(
            "run",
            listOf(
                tool("a", 0, state = ToolState.Error),
                tool("b", 1, state = ToolState.Error, permission = PermissionStatus.Denied),
                tool("c", 2),
            ),
            live = false,
        )
        assertEquals(1, run.failed)
        assertEquals(RunCategory.Read, run.category)
        assertNull("mixed", run.copy(rows = run.rows + tool("d", 3, name = "Bash")).category)
    }

    // Newest first, as the inverted list holds them: answer, two calls and a thought, the prompt.
    private val turn = rows(text("a", 50), tool("t2", 40), thought("th", 30), tool("t1", 20), user("u", 0))

    @Test fun aRunFoldsIntoOneLineWhereItsRowsWere() {
        val items = withWorkRuns(turn, expanded = { false }, working = false)
        assertEquals(listOf("a", "run-t1", "u"), keys(items))
        val run = (items[1] as ChatListItem.Run).run
        assertEquals("reading order inside", listOf("t1", "th", "t2"), run.rows.map { it.key })
        assertFalse(run.live)
    }

    @Test fun anOpenRunListsItsRowsUnderItsLine() {
        val items = withWorkRuns(turn, expanded = { it == "run-t1" }, working = false)
        assertEquals(listOf("a", "t2", "th", "t1", "run-t1", "u"), keys(items))
    }

    @Test fun aRunNeverCrossesAWorkGroupsHeader() {
        val group = AgentWorkGroup("work-a", null, emptyList(), false, false, 0, 1)
        val items = listOf(ChatListItem.Row(tool("t2", 40)), ChatListItem.WorkHeader(group, WorkHeaderPlacement.Trailing), ChatListItem.Row(tool("t1", 20)))
        assertEquals(listOf("t2", "work-a:collapse", "t1"), keys(withWorkRuns(items, { false }, working = false)))
    }

    @Test fun theNewestRunIsLiveWhileTheAgentWorksOrACallRuns() {
        val newest = rows(tool("t2", 40), tool("t1", 20), user("u", 0))
        assertTrue(((withWorkRuns(newest, { false }, working = true)[0]) as ChatListItem.Run).run.live)
        assertFalse(((withWorkRuns(newest, { false }, working = false)[0]) as ChatListItem.Run).run.live)
        // Prose after it: the run is done even while the agent works on.
        val answered = rows(text("a", 50)) + newest
        assertFalse(((withWorkRuns(answered, { false }, working = true)[1]) as ChatListItem.Run).run.live)
        val running = rows(text("a", 50), tool("t2", 40, state = ToolState.Running), tool("t1", 20))
        assertTrue(((withWorkRuns(running, { false }, working = false)[1]) as ChatListItem.Run).run.live)
    }

    @Test fun aThoughtTakesFromTheStepBeforeIt() {
        val list = listOf(text("a", 9_000), thought("th2", 8_000), tool("t", 2_000, completedAt = 5_000), thought("th1", 1_500), user("u", 0))
        assertEquals(mapOf("th2" to 3_000L, "th1" to 1_500L), thoughtDurations(list))
        assertEquals("nothing before it", emptyMap<String, Long>(), thoughtDurations(listOf(thought("th", 10))))
    }

    @Test fun aThoughtIsItsWordsWithoutTheItalicWrapper() {
        assertEquals("let me look", thoughtText(ChatMessage.AgentText("x", 0, "*let me look*", isThinking = true)))
        assertNull("an empty thought is no row", ChatReduction.buildRow(ChatMessage.AgentText("x", 0, "**", isThinking = true), true))
    }

    @Test fun aFinishedCallSaysHowLongItTookFromASecond() {
        assertEquals(2_500L, toolTook(call("Bash", at = 1_000, completedAt = 3_500)))
        assertNull("under a second", toolTook(call("Bash", at = 1_000, completedAt = 1_900)))
        assertNull("running", toolTook(call("Bash", state = ToolState.Running, at = 1_000)))
        assertNull("refused", toolTook(call("Bash", state = ToolState.Error, at = 0, completedAt = 9_000, permission = PermissionStatus.Denied)))
        assertEquals("from its approval", 1_000L, toolTook(call("Bash", at = 0, completedAt = 9_000).copy(startedAt = 8_000)))
        assertEquals("2.5s", formatToolTook(2_500))
        assertEquals("2m5s", formatToolTook(125_000))
    }

    @Test fun onlyAStoppedOrFailedTurnHasAnOutcome() {
        assertEquals(TurnOutcome.Cancelled, TurnOutcome.of("cancelled"))
        assertEquals(TurnOutcome.Failed, TurnOutcome.of("failed"))
        assertNull(TurnOutcome.of("completed"))
    }
}
