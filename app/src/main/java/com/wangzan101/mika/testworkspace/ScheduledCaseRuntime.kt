package com.wangzan101.mika.testworkspace

import android.content.Context
import androidx.annotation.StringRes
import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.trigger.ScheduledTestCase
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.record.RunStore
import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal data class ScheduledCaseAttempt(val title: String, val binding: ScheduledTestCase)

internal class ScheduledCaseBlocked(@StringRes val reason: Int) : IllegalStateException() {
    fun localized() = tr(R.string.mp_plan_blocked_reason, tr(reason))
}

internal object ScheduledCaseRuntime {
    data class Result(val runId: String, val passed: Boolean)
    // The trigger ledger claims the window first. All readers can derive its execution ID.
    fun executionId(windowKey: String): String = UUID.nameUUIDFromBytes("scheduled-case:$windowKey".toByteArray()).toString()

    fun matchesGoal(goal: String, key: String): Boolean = parseTestRunIdentity(goal)?.executionId == executionId(key)

    fun prepare(context: Context, binding: ScheduledTestCase, windowKey: String): String {
        val snapshot = TestCaseRepository.shared(context).prepareScheduledExecution(binding, executionId(windowKey)) {
            TestRunEnvironment.read(context, it)
        }
        return TestExecutionService(context).goal(snapshot.contract, snapshot.caseId, snapshot.caseVersion,
            snapshot.executionId, TestRouteBindingStore(File(context.filesDir, "test-route-bindings.json"))
                .routeId(snapshot.caseId, snapshot.caseVersion), TestRunMode.Regression)
    }

    fun recheck(context: Context, goal: String, windowKey: String) {
        val snapshot = TestCaseRepository.shared(context).execution(executionId(windowKey))
        val binding = snapshot?.scheduledCase?.takeIf { matchesGoal(goal, windowKey) }
            ?: throw ScheduledCaseBlocked(R.string.mp_plan_revision_unavailable)
        val revision = TestCaseRepository.shared(context).requireScheduledRevision(binding)
        val environment = revision.contract.targetApp?.let { TestRunEnvironment.read(context, it) }
        if (environment?.appVersion == null || environment.appVersion != snapshot.environment?.appVersion) {
            throw ScheduledCaseBlocked(R.string.mp_plan_target_changed)
        }
    }

    fun recordWithoutActions(context: Context, title: String, binding: ScheduledTestCase, windowKey: String,
        outcome: String, reason: String): String {
        val goal = buildString {
            append(title.testInstruction(TestRunMode.Regression))
            appendTestRunIdentity(binding.caseId, binding.version, executionId(windowKey), TestRunMode.Regression)
        }
        val now = System.currentTimeMillis()
        return RunStore(context).open(goal).use { run ->
            run.event(RunEvent.TaskStarted(now, title, ""))
            run.event(RunEvent.TaskEnded(now, outcome, reason, "environment"))
            run.runId
        }
    }

    fun finishReport(context: Context, key: String, attempt: ScheduledCaseAttempt, runId: String?,
        end: TaskState, blocked: Boolean, reason: String): Result {
        val runs = RunStore(context)
        val summary = runId?.let(runs::summary)
        val outcome = when {
            blocked -> "blocked"
            end is TaskState.Succeeded -> if (end.doubtful) "cannot_verify" else "succeeded"
            end == TaskState.Cancelled -> "cancelled"
            else -> "failed"
        }
        val passed = outcome == "succeeded" && summary?.let(::testRunResult) in setOf("pass", "done", "succeeded", "no_assertions")
        if (summary == null) {
            val id = recordWithoutActions(context, attempt.title, attempt.binding, key,
                if (outcome == "succeeded") "cannot_verify" else outcome,
                if (outcome == "succeeded") tr(R.string.mp_plan_no_evidence) else reason)
            return Result(id, false)
        }
        if ((blocked && summary.outcome != "blocked") || summary.endedAtMs == null || (summary.outcome == "succeeded" && outcome != "succeeded" &&
                summary.verdict !in setOf("fail", "cannot_verify"))) {
            runs.append(summary.id, RunEvent.TaskEnded(System.currentTimeMillis(), outcome, reason))
            runs.copyTo(summary.id, File(context.filesDir, "test-reports/${summary.id}"))
        }
        return Result(summary.id, passed)
    }

    fun recoverReport(context: Context, key: String, attempt: ScheduledCaseAttempt, runId: String?, reason: String): Result {
        val store = RunStore(context)
        val archive = File(context.filesDir, "test-reports")
        val finished = runId?.let { TestRunRepository(store, archive).finishedRun(it) }?.takeIf { matchesGoal(it.goal, key) }
        if (finished != null) return Result(finished.id, testRunResult(finished) in setOf("pass", "done", "succeeded", "no_assertions"))
        val partial = runId?.let(store::summary)?.takeIf { matchesGoal(it.goal, key) }
        if (partial != null) {
            store.append(partial.id, RunEvent.TaskEnded(System.currentTimeMillis(), "unverified", reason))
            store.copyTo(partial.id, archive.resolve(partial.id))
            return Result(partial.id, false)
        }
        return Result(recordWithoutActions(context, attempt.title, attempt.binding, key, "unverified", reason), false)
    }

    // Keep the legacy trigger window schema intact; reports are loaded directly by this ID.
    fun reportReference(runId: String): String = "test-report:$runId"
    fun reportId(reference: String?): String? = reference?.takeIf { it.startsWith("test-report:") }?.substringAfter(':')
}
