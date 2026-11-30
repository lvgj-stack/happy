package com.slopus.happy.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slopus.happy.chat.ChatMessage
import com.slopus.happy.chat.ChatReduction
import com.slopus.happy.chat.ChatRow
import com.slopus.happy.chat.ChatSessionInfo
import com.slopus.happy.chat.ChatSnapshot
import com.slopus.happy.chat.ChatState
import com.slopus.happy.chat.ToolCall
import com.slopus.happy.chat.ToolState
import com.slopus.happy.chat.TurnOutcome
import com.slopus.happy.data.SessionRecord
import com.slopus.happy.ui.PHONE
import com.slopus.happy.ui.assertActionsLabelled
import com.slopus.happy.ui.hasRole
import com.slopus.happy.ui.setHappyContent
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Orca's work runs and thoughts as the relay chat draws them, behind the
 * `groupToolCalls` setting: back-to-back calls are one line that opens to
 * their rows, a thought is "Thought for 2s" that opens to its words, the
 * newest run reads in the present tense while the agent works, and a
 * stopped turn's fold says "Interrupted after …".
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = PHONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatWorkRunsTest {
    @get:Rule
    val rule = createComposeRule()

    private val info = ChatSessionInfo.from(
        SessionRecord("s", 0, 0, 1, true, 0, """{"path":"/repo","host":"devbox","summary":{"text":"Chat","updatedAt":1}}""", 1, null, 1, "", null),
    )

    private fun tool(id: String, at: Long, name: String, input: String, state: ToolState = ToolState.Completed, turn: String? = null) = ChatReduction.buildRow(
        ChatMessage.ToolCallMessage(
            id, at,
            ToolCall(name = name, state = state, input = Json.parseToJsonElement(input), createdAt = at, completedAt = if (state == ToolState.Running) null else at + 500),
            turn = turn,
        ),
        true,
    )!!

    private fun answer(at: Long, turn: String? = null) = ChatReduction.buildRow(ChatMessage.AgentText("a1", at, "All done", turn = turn), true)!!
    private val prompt = ChatReduction.buildRow(ChatMessage.UserText("u1", "l1", 0, "Do it"), true)!!
    private val read = """{"file_path":"/repo/a.kt"}"""
    private val ls = """{"command":"ls"}"""

    private fun show(rows: List<ChatRow>, thinking: Boolean = false, group: Boolean = true, outcomes: Map<String, TurnOutcome> = emptyMap()) = rule.setHappyContent {
        ChatScreen(
            state = ChatState(ChatSnapshot(rows, loaded = true, turnOutcomes = outcomes), info, sessionLoaded = true, online = true, thinking = thinking),
            draft = "",
            bubbleColor = "gray",
            actions = ChatScreenActions(),
            groupToolCalls = group,
        )
    }

    private fun tools(count: Int) = rule.onAllNodes(hasTestTag(ToolTags.CARD) or hasTestTag(ToolTags.COMPACT), useUnmergedTree = true).assertCountEquals(count)

    private fun runs(count: Int) = rule.onAllNodesWithTag(WorkRunTags.RUN, useUnmergedTree = true).assertCountEquals(count)

    private fun openTurn() {
        rule.onNodeWithText("Worked 1m2s", useUnmergedTree = true).performClick()
        rule.waitForIdle()
    }

    // Newest first: the answer, a command and a read before it, the prompt.
    private val calls = listOf(answer(63_000), tool("t2", 5_000, "Bash", ls), tool("t1", 1_000, "Read", read), prompt)

    @Test
    fun backToBackCallsAreOneLineThatOpens() {
        show(calls)
        openTurn()
        runs(1)
        tools(0)
        rule.onNodeWithText("Read 1 file, ran 1 command", useUnmergedTree = true).assertExists()
        rule.onNode(hasText("Read 1 file, ran 1 command") and hasRole(Role.Button) and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).assertExists()
        rule.assertActionsLabelled()
        rule.onNodeWithTag(WorkRunTags.RUN, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        tools(2)
        rule.onNode(hasText("Read 1 file, ran 1 command") and SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).assertExists()
        rule.onNodeWithTag(WorkRunTags.RUN, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        tools(0)
    }

    // Spec: 16 in from the column, at least 28 high, the glyph 16 and the chevron at the end.
    @Test
    fun theLineSitsLikeTheChatsOtherQuietLines() {
        show(calls)
        openTurn()
        val line = rule.onNodeWithTag(WorkRunTags.RUN, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16f, line.left.value, 0.34f)
        assertEquals(411f - 16f, line.right.value, 0.34f)
        assertTrue("at least 28 high: ${line.height}", line.height >= 28.dp - 0.34.dp)
        val icon = rule.onNodeWithTag(WorkRunTags.RUN_ICON, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16f, icon.width.value, 0.34f)
        assertEquals(16f, icon.left.value, 0.34f)
        val chevron = rule.onNodeWithTag(WorkRunTags.CHEVRON, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the chevron follows the words", chevron.left > icon.right)
    }

    @Test
    fun aThoughtIsOneLineThatOpensToItsWords() {
        val thought = ChatReduction.buildRow(ChatMessage.AgentText("th", 2_000, "*Let me look at the tests*", isThinking = true), true)!!
        show(listOf(answer(63_000), thought, prompt))
        rule.onNodeWithText("Worked 1m1s", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Thought for 2s", useUnmergedTree = true).assertExists()
        rule.onAllNodesWithTag(WorkRunTags.THOUGHT_BODY, useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithText("Thought for 2s", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(WorkRunTags.THOUGHT_BODY, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Let me look at the tests", substring = true, useUnmergedTree = true).assertExists()
    }

    // While the agent works the newest run is in the present tense, the latest call beside it.
    @Test
    fun theNewestRunReadsLiveWhileTheAgentWorks() {
        show(listOf(tool("t2", 5_000, "Bash", ls, state = ToolState.Running), tool("t1", 1_000, "Read", read), prompt), thinking = true)
        runs(1)
        rule.onNodeWithText("Reading 1 file, running 1 command · ls", useUnmergedTree = true).assertExists()
    }

    @Test
    fun offEveryCallIsItsOwnRowAndThoughtsStayHidden() {
        val thought = ChatReduction.buildRow(ChatMessage.AgentText("th", 2_000, "*hmm*", isThinking = true), true)!!
        show(listOf(answer(63_000), tool("t2", 5_000, "Bash", ls), thought, tool("t1", 1_000, "Read", read), prompt), group = false)
        runs(0)
        tools(2)
        rule.onAllNodesWithTag(WorkRunTags.THOUGHT, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aStoppedTurnSaysItWasInterrupted() {
        show(
            listOf(answer(63_000, turn = "A"), tool("t1", 1_000, "Read", read, turn = "A"), prompt),
            outcomes = mapOf("A" to TurnOutcome.Cancelled),
        )
        rule.onNodeWithText("Interrupted after 1m2s", useUnmergedTree = true).assertExists()
    }
}
