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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.core.record.RunSummary
import com.wangzan101.mika.testworkspace.TestAssertionEvidence
import com.wangzan101.mika.testworkspace.TestFailureEvidence
import com.wangzan101.mika.testworkspace.TestRunEnvironment
import com.wangzan101.mika.testworkspace.testRunResult
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

internal fun workspaceRunStatus(run: RunSummary): String {
    if (run.endedAtMs == null) return "运行中"
    return when (testRunResult(run)) {
        "pass" -> "通过"
        "fail" -> "断言失败"
        "blocked", "failed" -> "运行受阻"
        "cannot_verify", "partial", "unknown" -> "无法判定"
        "cancelled", "canceled" -> "已取消"
        "done", "succeeded" -> "执行完成"
        else -> "待核实"
    }
}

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
            Text(title ?: "测试运行", style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
            Text(workspaceRunStatus(run), style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
            caseVersion?.let { Text("用例版本  v$it", style = MikaType.Caption, color = MikaTheme.colors.ink3) }
            Text("运行 ID  ${run.id}", style = MikaType.Caption, color = MikaTheme.colors.ink3)
            Text(
                if (environment == null) stringResource(R.string.mp_home_no_environment)
                else "${environment.appPackage ?: "目标未知"} · ${environment.appVersion ?: "版本未知"}\n${environment.device}",
                style = MikaType.Caption, color = MikaTheme.colors.ink3,
            )
            run.answerOrReason?.let { Text(it, style = MikaType.Body, color = MikaTheme.colors.ink2) }
        }
    }
    if (assertions.isNotEmpty()) {
        GroupLabel(stringResource(R.string.mp_home_assertions))
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                assertions.forEach { check ->
                    val label = when (check.status) {
                        "met" -> "通过"
                        "unmet" -> "失败"
                        else -> "无法判定"
                    }
                    Text("$label · ${check.criterion}", style = MikaType.Body, color = MikaTheme.colors.ink)
                    check.detail?.let { Text(it, style = MikaType.Caption, color = MikaTheme.colors.ink3) }
                }
            }
        }
    }
    if (evidence.isNotEmpty()) GroupLabel(stringResource(R.string.mp_home_failed_evidence))
    evidence.forEach { item ->
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.step, style = MikaType.BodyStrong, color = MikaTheme.colors.ink)
                Text(item.detail, style = MikaType.Caption, color = MikaTheme.colors.ink2)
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
