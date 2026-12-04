package com.wangzan101.mika.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.core.record.RunSummary
import com.wangzan101.mika.testworkspace.TestAssertionEvidence
import com.wangzan101.mika.testworkspace.TestFailureEvidence
import com.wangzan101.mika.testworkspace.TestRunEnvironment
import com.wangzan101.mika.testworkspace.TestReportCopy
import com.wangzan101.mika.testworkspace.displayTestText
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

internal fun workspaceRunStatus(run: RunSummary): String = TestReportCopy.result(run)

@Composable
internal fun WorkspaceReport(
    run: RunSummary,
    title: String?,
    environment: TestRunEnvironment?,
    caseVersion: Int?,
    assertions: List<TestAssertionEvidence>,
    evidence: List<TestFailureEvidence>,
    onTimeline: () -> Unit,
    onRetest: (() -> Unit)?,
    onExplore: (() -> Unit)?,
    onDraft: (() -> Unit)?,
) {
    GroupCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(displayTestText(title ?: "测试运行"), style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
            Text(workspaceRunStatus(run), style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
            caseVersion?.let { Text("用例版本  v$it", style = MikaType.Caption, color = MikaTheme.colors.ink3) }
            Text("运行 ID  ${run.id}", style = MikaType.Caption, color = MikaTheme.colors.ink3)
            Text(
                if (environment == null) stringResource(R.string.mp_home_no_environment)
                else "${environment.appPackage ?: "目标未知"} · ${environment.appVersion ?: "版本未知"}\n${environment.device}",
                style = MikaType.Caption, color = MikaTheme.colors.ink3,
            )
            Text("执行步数  ${run.steps}", style = MikaType.Caption, color = MikaTheme.colors.ink3)
            run.stepLimit?.let { Text("步数上限  $it", style = MikaType.Caption, color = MikaTheme.colors.ink3) }
            run.answerOrReason?.takeIf(String::isNotBlank)?.let { original ->
                if (TestReportCopy.isChinese(original)) {
                    Text(displayTestText(original), style = MikaType.Body, color = MikaTheme.colors.ink2)
                } else {
                    var showOriginal by remember(run.id) { mutableStateOf(false) }
                    TextButton(onClick = { showOriginal = !showOriginal }) {
                        Text(if (showOriginal) "收起运行原文" else "查看运行原文")
                    }
                    if (showOriginal) Text(displayTestText(original), style = MikaType.Body, color = MikaTheme.colors.ink2)
                }
            }
        }
    }
    if (assertions.isNotEmpty()) {
        GroupLabel(stringResource(R.string.mp_home_assertions))
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                assertions.forEach { check ->
                    Text("${TestReportCopy.status(check.status)} · ${displayTestText(check.criterion)}",
                        style = MikaType.Body, color = MikaTheme.colors.ink)
                    check.detail?.let { Text(displayTestText(it), style = MikaType.Caption, color = MikaTheme.colors.ink3) }
                }
            }
        }
    }
    if (evidence.isNotEmpty()) GroupLabel(stringResource(R.string.mp_home_failed_evidence))
    evidence.forEach { item ->
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.step, style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                Text(displayTestText(item.detail), style = MikaType.Caption, color = MikaTheme.colors.ink2)
                val picture = remember(item.screenshot) {
                    item.screenshot?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                }
                if (picture != null) Image(picture, stringResource(R.string.mp_home_failure_image), Modifier.fillMaxWidth())
                else Text(stringResource(R.string.mp_home_no_screenshot), style = MikaType.Caption, color = MikaTheme.colors.ink3)
            }
        }
    }
    TextButton(onClick = onTimeline) { Text(stringResource(R.string.mp_home_full_timeline)) }
    onRetest?.let { TextButton(onClick = it) { Text(stringResource(R.string.mp_home_retest)) } }
    onExplore?.let { TextButton(onClick = it) { Text(stringResource(R.string.mp_home_separate_exploration)) } }
    onDraft?.let { TextButton(onClick = it) { Text(stringResource(R.string.mp_home_review_and_save)) } }
}
