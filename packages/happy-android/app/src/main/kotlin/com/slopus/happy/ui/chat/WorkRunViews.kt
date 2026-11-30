package com.slopus.happy.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.slopus.happy.R
import com.slopus.happy.chat.ChatRow
import com.slopus.happy.chat.RunCategory
import com.slopus.happy.chat.WorkRun
import com.slopus.happy.chat.formatWorkDuration
import com.slopus.happy.chat.runSentence
import com.slopus.happy.chat.tools.ToolIcon
import com.slopus.happy.chat.tools.toolActivityLabel
import com.slopus.happy.text.pluralResource
import com.slopus.happy.ui.components.Icon
import com.slopus.happy.ui.components.Ionicon
import com.slopus.happy.ui.components.ShimmerSpec
import com.slopus.happy.ui.components.rememberReduceMotion
import com.slopus.happy.ui.components.shimmer
import com.slopus.happy.ui.theme.HappyTheme
import com.slopus.happy.ui.theme.happyTextStyle

object WorkRunTags {
    const val RUN = "workRun.line"
    const val RUN_ICON = "workRun.icon"
    const val RUN_TEXT = "workRun.text"
    const val CHEVRON = "workRun.chevron"
    const val THOUGHT = "thought.line"
    const val THOUGHT_LABEL = "thought.label"
    const val THOUGHT_BODY = "thought.body"
}

/**
 * Orca's tool-run header and reasoning row, sized as this chat's other quiet
 * lines (AgentWorkGroupHeader): 16 in from the column, 2 above and below,
 * at least 28 high with 4 above and below, radius 4, 0.6 while pressed.
 */
object WorkRunSpec {
    val marginHorizontal = 16.dp
    val marginVertical = 2.dp
    val minHeight = 28.dp
    val paddingVertical = 4.dp
    val gap = 8.dp
    val radius = 4.dp
    val icon = 16.dp
    val chevron = 13.dp
    val text = happyTextStyle(fontSize = 14, lineHeight = 20)
    /** A run's sentence wraps to two lines at most (Orca's line-clamp-2). */
    const val MAX_LINES = 2
    /** The newest call beside a live sentence, and a thought's words, are fainter still. */
    const val FAINT = 0.7f
    const val PRESSED_OPACITY = 0.6f
    /** A thought's words open under its label, in line with the label's text. */
    val bodyIndent = 24.dp
    val bodyPaddingBottom = 6.dp
}

/** How long each thought on screen took, by row key ([com.slopus.happy.chat.thoughtDurations]). */
val LocalThoughtDurations = staticCompositionLocalOf<Map<String, Long>> { emptyMap() }

/** The glyph for a run's calls: their category's, or a wrench when they differ (Orca). */
private fun runIcon(category: RunCategory?): ToolIcon = when (category) {
    RunCategory.Read -> ToolIcon.Read
    RunCategory.Search -> ToolIcon.Search
    RunCategory.Command -> ToolIcon.Terminal
    RunCategory.Edit -> ToolIcon.Edit
    RunCategory.Web -> ToolIcon.Web
    RunCategory.Agent -> ToolIcon.Task
    RunCategory.Todo -> ToolIcon.Todo
    RunCategory.Mcp -> ToolIcon.Mcp
    RunCategory.Other, null -> ToolIcon.Construct
}

@Composable
private fun QuietLine(
    tag: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .padding(horizontal = WorkRunSpec.marginHorizontal, vertical = WorkRunSpec.marginVertical)
            .testTag(tag)
            .fillMaxWidth()
            .defaultMinSize(minHeight = WorkRunSpec.minHeight)
            .alpha(pressedAlpha(interaction, WorkRunSpec.PRESSED_OPACITY))
            .clip(RoundedCornerShape(WorkRunSpec.radius))
            .clickable(interaction, indication = null, role = Role.Button, onClick = onToggle)
            // TalkBack says whether the line is open, and offers the other way.
            .semantics { if (expanded) collapse { onToggle(); true } else expand { onToggle(); true } }
            .padding(vertical = WorkRunSpec.paddingVertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WorkRunSpec.gap),
    ) {
        content()
    }
}

@Composable
private fun Chevron(expanded: Boolean) {
    Icon(
        if (expanded) Ionicon.ChevronDown else Ionicon.ChevronForward,
        WorkRunSpec.chevron,
        HappyTheme.colors.textSecondary,
        Modifier.testTag(WorkRunTags.CHEVRON),
    )
}

/**
 * A run of calls and thoughts as one line (Orca's NativeChatToolRun): the
 * calls' glyph (a wrench when mixed), then their sentence ("Read 3 files,
 * ran 2 commands") in 14/20 textSecondary over at most two lines, then a
 * chevron, forward while folded and down while open. Folded by default,
 * also while live: then the sentence is in the present tense, the newest
 * call follows it after " · " at 0.7, and a sheen sweeps the words (none
 * with animations off). Once settled, calls that failed follow as " · 2
 * failed" in textDestructive. A tap opens or folds it.
 */
@Composable
fun WorkRunLine(run: WorkRun, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val colors = HappyTheme.colors
    val words = rememberToolText()
    val calls = run.calls
    val sentence = remember(calls, run.live, words) { runSentence(calls, run.live, words) }
    val latest = if (run.live) remember(calls, words) { calls.lastOrNull()?.let { toolActivityLabel(it, words) } } else null
    val failed = run.failed.takeIf { it > 0 && !run.live }?.let { pluralResource(R.plurals.run_failed, it, it) }
    val sweeps = run.live && !rememberReduceMotion()
    QuietLine(WorkRunTags.RUN, expanded, onToggle, modifier) {
        ToolIconView(runIcon(run.category), WorkRunSpec.icon, colors.textSecondary, Modifier.size(WorkRunSpec.icon).testTag(WorkRunTags.RUN_ICON))
        Text(
            buildAnnotatedString {
                append(sentence)
                if (latest != null) withStyle(SpanStyle(color = colors.textSecondary.copy(alpha = colors.textSecondary.alpha * WorkRunSpec.FAINT))) { append(" · $latest") }
                if (failed != null) withStyle(SpanStyle(color = colors.textDestructive)) { append(" · $failed") }
            },
            style = WorkRunSpec.text,
            color = colors.textSecondary,
            maxLines = WorkRunSpec.MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .testTag(WorkRunTags.RUN_TEXT)
                .then(if (sweeps) Modifier.shimmer(ShimmerSpec.sheen(colors.textSecondary, colors.surface)) else Modifier),
        )
        Chevron(expanded)
    }
}

/**
 * A thought as one line (Orca's NativeChatReasoningRow): a 16 light bulb,
 * "Thought for 12s" (at least a second; "Thought" when how long is not
 * known) in 14/20 textSecondary, and the chevron. A tap opens its words
 * under it, 24 in so they line up with the label, at 0.7, 6 above what
 * follows. [durationMs] comes from the step before it.
 */
@Composable
fun ThoughtLine(row: ChatRow.Thinking, durationMs: Long?, modifier: Modifier = Modifier) {
    val colors = HappyTheme.colors
    var expanded by rememberSaveable(row.key) { mutableStateOf(false) }
    val label = if (durationMs == null) {
        stringResource(R.string.run_thought)
    } else {
        stringResource(R.string.run_thought_for, formatWorkDuration(maxOf(1_000L, durationMs)))
    }
    Column(modifier.fillMaxWidth()) {
        QuietLine(WorkRunTags.THOUGHT, expanded, { expanded = !expanded }) {
            ToolIconView(ToolIcon.Reasoning, WorkRunSpec.icon, colors.textSecondary, Modifier.size(WorkRunSpec.icon))
            Text(
                label,
                style = WorkRunSpec.text,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).testTag(WorkRunTags.THOUGHT_LABEL),
            )
            Chevron(expanded)
        }
        if (expanded) {
            MarkdownView(
                row.blocks,
                Modifier
                    .padding(start = WorkRunSpec.marginHorizontal + WorkRunSpec.bodyIndent, end = WorkRunSpec.marginHorizontal, bottom = WorkRunSpec.bodyPaddingBottom)
                    .alpha(WorkRunSpec.FAINT)
                    .testTag(WorkRunTags.THOUGHT_BODY),
            )
        }
    }
}
