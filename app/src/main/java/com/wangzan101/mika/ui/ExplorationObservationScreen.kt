package com.wangzan101.mika.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.confirm.ConfirmationCopy
import com.wangzan101.mika.confirm.ConfirmationNotifier
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.takeover.TakeoverQueue
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.testworkspace.TestCaseExecutionSnapshot
import com.wangzan101.mika.testworkspace.TestReportCopy
import com.wangzan101.mika.testworkspace.TestRunMode
import com.wangzan101.mika.testworkspace.displayTestText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wangzan101.mika.ui.components.PageBackground
import com.wangzan101.mika.ui.components.TopBar
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

@Composable
internal fun ExplorationObservationScreen(
    snapshot: TestCaseExecutionSnapshot?,
    run: TaskRun?,
    takeoverQueue: TakeoverQueue,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val state = run?.state?.collectAsStateWithLifecycle()?.value
    val runId = run?.runId?.collectAsStateWithLifecycle()?.value
    val issues = run?.explorationIssues?.collectAsStateWithLifecycle()?.value.orEmpty()
    val display = run?.displayId?.collectAsStateWithLifecycle()?.value ?: -1
    val stage = run?.takeoverStage?.collectAsStateWithLifecycle()?.value
    val active = run != null && state !is TaskState.Terminal
    if (run != null && active && snapshot?.mode == TestRunMode.Exploration) {
        LifecycleResumeEffect(run.key) {
            val observation = (context.applicationContext as MikaApp).capsule.observeExploration(run.key)
            onPauseOrDispose { observation.close() }
        }
    }
    val frame = run?.frames?.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)?.value
        ?.takeIf { active && stage != Takeover.Stage.HandedOver && run.frames.value != null && !it.isRecycled }
    val target = snapshot?.contract?.targetApp
    val appLabel = remember(context, target) { target?.let { ConfirmationNotifier.appLabel(context, it) } }
    val problem = run?.takeover?.problem?.collectAsStateWithLifecycle()?.value
    val specialStatus = when {
        stage == Takeover.Stage.HandedOver -> stringResource(R.string.mp_explore_on_main_screen)
        state is TaskState.Terminal -> stringResource(R.string.mp_explore_report_preparing)
        state == null -> stringResource(R.string.mp_home_awaiting)
        else -> null
    }
    val currentStep = (state as? TaskState.Running)?.step
    val currentIssue = currentStep?.let { step -> issues.lastOrNull { it.step == step } }
    var historyExpanded by rememberSaveable(run?.key) { mutableStateOf(false) }

    PageBackground {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            val title = if (snapshot?.mode == TestRunMode.Regression) "固定回归观察"
                else stringResource(R.string.mp_explore_observation)
            TopBar(title, MikaIcons.Back, onBack, stringResource(R.string.back))
            Column(
                Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                appLabel?.let { Text(it, style = MikaType.BodyStrong, color = MikaTheme.colors.ink) }
                if (specialStatus == null) RunLiveStatus(state)
                else Text(specialStatus, style = MikaType.Caption, color = MikaTheme.colors.ink2)
                if (issues.isNotEmpty()) {
                    TextButton(onClick = { historyExpanded = !historyExpanded }) {
                        Text(stringResource(
                            if (historyExpanded) R.string.mp_explore_hide_issues else R.string.mp_explore_issue_count,
                            issues.size,
                        ))
                    }
                    if (historyExpanded || currentIssue != null) {
                        val shownIssues = if (historyExpanded) issues.asReversed() else listOfNotNull(currentIssue)
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 148.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(shownIssues) { issue -> ExplorationIssueDetails(runId, issue) }
                        }
                    }
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().clip(MikaShapes.Card).background(MikaTheme.colors.fill),
                    contentAlignment = Alignment.Center,
                ) {
                    if (frame != null) {
                        ZoomableFrame(frame, stringResource(R.string.mp_explore_watch), Modifier.fillMaxSize())
                    } else {
                        Text(
                            stringResource(when {
                                stage == Takeover.Stage.HandedOver -> R.string.mp_explore_handed_over_preview
                                state is TaskState.Terminal -> R.string.mp_explore_report_preparing
                                display >= 0 -> R.string.mp_explore_preview_unavailable
                                else -> R.string.mp_explore_waiting_screen
                            }),
                            Modifier.padding(16.dp), style = MikaType.Body, color = MikaTheme.colors.ink2, textAlign = TextAlign.Center,
                        )
                    }
                }
                if (run != null && state != null && active) {
                    key(state::class, run.key) {
                        ExplorationActions(run, state, stage, problem, takeoverQueue)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorationIssueDetails(runId: String?, issue: RunEvent.ExplorationIssue) {
    val context = LocalContext.current
    val screenshot = issue.screenshotId ?: issue.beforeScreenshotId
    val image by produceState<ImageBitmap?>(null, runId, screenshot) {
        value = null
        value = withContext(Dispatchers.IO) {
            if (runId == null || screenshot == null) return@withContext null
            RunStore(context).screen(runId, screenshot)?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${stringResource(R.string.step_number, issue.step)} · ${TestReportCopy.issueTitle(issue.kind)}",
            style = MikaType.BodyStrong, color = if (issue.blocked) MikaTheme.colors.bad else MikaTheme.colors.warn)
        Text(displayTestText(TestReportCopy.issueDetail(issue)), style = MikaType.Caption, color = MikaTheme.colors.ink2)
        image?.let {
            Image(it, if (issue.screenshotId == null) "异常前截图" else "现场截图",
                Modifier.fillMaxWidth().heightIn(max = 100.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExplorationActions(
    run: TaskRun,
    state: TaskState,
    stage: Takeover.Stage?,
    problem: Takeover.Problem?,
    queue: TakeoverQueue,
) {
    val context = LocalContext.current
    var reply by remember(state as? TaskState.WaitingInput) { mutableStateOf("") }
    val takeover = run.takeover
    val waitKey = takeover?.waitKey
    val queueChange by queue.changes.collectAsStateWithLifecycle()
    val canTakeOver = remember(takeover, queueChange) { takeover?.let(queue::isFirst) == true }
    Column(Modifier.fillMaxWidth().heightIn(max = 204.dp).verticalScroll(rememberScrollState())) {
        when (state) {
            is TaskState.WaitingTakeover -> {
                val detail = when (problem) {
                    Takeover.Problem.MoveToMainFailed -> R.string.takeover_move_to_main_failed
                    Takeover.Problem.MoveBackFailed -> R.string.takeover_move_back_failed
                    Takeover.Problem.WebBusy -> R.string.takeover_web_busy
                    null -> R.string.task_takeover_queued.takeIf { stage == Takeover.Stage.Waiting && !canTakeOver }
                }
                val message = if (stage == Takeover.Stage.HandedOver) displayTestText(state.message) else null
                val payment = StatusCopy.paymentLines(state.item, state.amount, state.address)?.let(::displayTestText)
                listOfNotNull(message, payment, detail?.let { stringResource(it) })
                    .joinToString("\n").takeIf { it.isNotBlank() }?.let { Text(it, style = MikaType.Caption) }
            }
            is TaskState.WaitingInput -> if (state.options.isNullOrEmpty()) {
                OutlinedTextField(reply, { reply = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.action_reply)) })
            }
            is TaskState.WaitingConfirmation -> {
                val app = remember(context, state.request.app) { ConfirmationNotifier.appLabel(context, state.request.app) }
                Text(displayTestText(ConfirmationCopy.detail(state.request, app)) + "\n" + ConfirmationCopy.NOTE, style = MikaType.Caption)
            }
            else -> Unit
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (state) {
                is TaskState.WaitingTakeover -> when (stage) {
                    Takeover.Stage.Waiting -> {
                        TextButton(onClick = { TaskService.takeOver(context, waitKey, run.key) }, enabled = canTakeOver) {
                            Text(stringResource(R.string.action_take_over))
                        }
                        TextButton(onClick = { TaskService.skip(context, waitKey, run.key) }) { Text(stringResource(R.string.action_skip)) }
                    }
                    Takeover.Stage.HandedOver -> {
                        TextButton(onClick = { TaskService.handBack(context, waitKey, run.key) }) { Text(stringResource(R.string.action_hand_back)) }
                        TextButton(onClick = { TaskService.finishedMyself(context, waitKey, run.key) }) {
                            Text(stringResource(R.string.action_finished_myself))
                        }
                    }
                    else -> Unit
                }
                is TaskState.WaitingInput -> {
                    val options = state.options.orEmpty()
                    if (options.isEmpty()) {
                        TextButton(onClick = { TaskService.answer(context, reply, run.key) }, enabled = reply.isNotBlank()) {
                            Text(stringResource(R.string.action_reply))
                        }
                    } else options.forEach { option ->
                        TextButton(onClick = { TaskService.answer(context, option, run.key) }) { Text(displayTestText(option)) }
                    }
                }
                is TaskState.WaitingConfirmation -> {
                    val requestKey = ConfirmationNotifier.requestKey(state)
                    TextButton(onClick = { TaskService.decline(context, requestKey, run.key) }) { Text(stringResource(R.string.chat_refuse)) }
                    TextButton(onClick = { TaskService.approve(context, requestKey, run.key) }) { Text(stringResource(R.string.chat_allow_once)) }
                }
                is TaskState.Held -> if (state.reason.resumable) {
                    TextButton(onClick = { TaskService.resume(context, run.key) }) { Text(stringResource(R.string.chat_continue)) }
                }
                else -> Unit
            }
            TextButton(onClick = { TaskService.cancel(context, run.key) }) {
                Text(stringResource(R.string.mp_home_stop), color = MikaTheme.colors.bad)
            }
        }
    }
}
