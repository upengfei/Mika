package com.wangzan101.mika.testworkspace

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.content.Context
import android.os.Build
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.automation.TestTaskContract
import com.wangzan101.mika.core.automation.TestTaskContracts
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerRuntime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSummary
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.UUID

data class TestExecutionReceipt(
    val executionId: String,
    val taskId: String,
    val taskSchemaVersion: Int,
    val startedAtMs: Long,
    val explorationStepLimit: Int? = null,
)

internal const val DEFAULT_EXPLORATION_STEP_LIMIT = 50
internal val EXPLORATION_STEP_LIMIT_RANGE = 1..500

private val APP_PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

@Serializable
enum class TestRunMode { Regression, Exploration }

@Serializable
data class TestRunEnvironment(
    val appPackage: String?,
    val appVersion: String?,
    val device: String,
    val workbenchBuild: String,
) {
    companion object {
        fun read(context: Context, appPackage: String?): TestRunEnvironment {
            val version = appPackage?.let { target ->
                runCatching {
                    context.packageManager.getPackageInfo(target, 0).let { info ->
                        "${info.versionName ?: "?"}#${info.longVersionCode}"
                    }
                }.getOrNull()
            }
            return TestRunEnvironment(appPackage, version, "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}",
                "${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_HASH}")
        }
    }
}

/** Test workspace entry point; the actual phone operation remains Mika's TaskService. */
class TestExecutionService private constructor(
    private val startTask: (goal: String, conversationId: String?) -> Unit,
    private val clock: () -> Long,
    private val scheduleTask: (id: String, conversationId: String, goal: String, atMs: Long, intervalMs: Long) -> Unit,
    private val routeLookup: (caseId: String, version: Int) -> String? = { _, _ -> null },
) {
    constructor(startTask: (goal: String, conversationId: String?) -> Unit) : this(startTask, System::currentTimeMillis, { _, _, _, _, _ -> })

    constructor(
        startTask: (goal: String, conversationId: String?) -> Unit,
        scheduleTask: (id: String, conversationId: String, goal: String, atMs: Long, intervalMs: Long) -> Unit,
    ) : this(startTask, System::currentTimeMillis, scheduleTask)

    constructor(context: Context) : this(
        startTask = { goal, conversationId -> TaskService.start(context, goal, conversationId) },
        clock = System::currentTimeMillis,
        scheduleTask = { id, conversationId, goal, atMs, intervalMs ->
            TriggerRuntime.schedule(context, TriggerDefinition(id, conversationId, goal, atMs, intervalMs))
        },
        routeLookup = { caseId, version -> TestRouteBindingStore(File(context.filesDir, "test-route-bindings.json")).routeId(caseId, version) },
    )

    fun start(
        contract: TestTaskContract,
        conversationId: String? = null,
        caseId: String = contract.id,
        caseVersion: Int = 1,
        mode: TestRunMode? = null,
        explorationStepLimit: Int? = null,
        onPrepared: (TestExecutionReceipt) -> Unit = {},
    ): TestExecutionReceipt {
        TestTaskContracts.requireValid(contract)
        if (mode == TestRunMode.Exploration) require(contract.targetApp?.let { APP_PACKAGE.matches(it) } == true) { "需要有效的测试 App 包名。" }
        require(caseVersion > 0) { "caseVersion must be positive" }
        val limit = if (mode == TestRunMode.Exploration) {
            (explorationStepLimit ?: DEFAULT_EXPLORATION_STEP_LIMIT).also {
                require(it in EXPLORATION_STEP_LIMIT_RANGE) { "最大探索步数须为 1–500。" }
            }
        } else null
        val executionId = UUID.randomUUID().toString()
        val startedAtMs = clock()
        val receipt = TestExecutionReceipt(executionId, contract.id, caseVersion, startedAtMs, limit)
        val route = if (mode == TestRunMode.Exploration) null else routeLookup(caseId, caseVersion)
        onPrepared(receipt)
        startTask(goal(contract, caseId, caseVersion, executionId, route, mode), conversationId)
        return receipt
    }

    fun schedule(contract: TestTaskContract, conversationId: String, firstAtMs: Long): TestScheduleReceipt {
        TestTaskContracts.requireValid(contract)
        val intervalMs = requireNotNull(contract.schedule?.intervalMinutes) { "task has no schedule" }.toLong() * 60_000L
        val scheduleId = "test-${contract.id}"
        scheduleTask(scheduleId, conversationId, goal(contract, contract.id, contract.schemaVersion, "schedule-$scheduleId", routeLookup(contract.id, contract.schemaVersion)), firstAtMs, intervalMs)
        return TestScheduleReceipt(scheduleId, firstAtMs, intervalMs)
    }

    internal fun restart(
        source: TestCaseExecutionSnapshot,
        conversationId: String?,
        onPrepared: (TestExecutionReceipt) -> Unit,
    ): TestExecutionReceipt = start(
        source.contract, conversationId, source.caseId, source.caseVersion, source.mode, source.explorationStepLimit, onPrepared,
    )

    fun goal(contract: TestTaskContract, caseId: String = contract.id, caseVersion: Int = contract.schemaVersion, executionId: String = UUID.randomUUID().toString(), routeId: String? = null, mode: TestRunMode? = null): String = buildString {
        append(contract.command.testInstruction(mode))
        if (contract.steps.isNotEmpty()) {
            append("\n\nRequired steps:\n")
            contract.steps.forEachIndexed { index, step -> append("${index + 1}. ${step.instruction.testInstruction(mode)}\n") }
        }
        append("\nTest task id: ").append(contract.id)
        appendTestRunIdentity(caseId, caseVersion, executionId, mode)
        routeId?.let { append("\nTest route id: ").append(it) }
        if (mode == TestRunMode.Exploration) {
            contract.targetApp?.let { append("\nTest exploration target: ").append(it) }
            append("\n只在指定测试应用内探索。遇到权限或前置条件无法满足时停止并如实记录。")
        }
        append("\nAssertions to verify:\n")
        contract.assertions.forEach { append("- ${it.id}: ${it.description.testInstruction(mode)}\n") }
    }

}

// Keep generated identity lines distinct from user-authored instructions.
internal fun String.testInstruction(mode: TestRunMode?): String = if (mode == null) this else
    lineSequence().joinToString("\n") { if (it.trimStart().startsWith("Test ")) "› $it" else it }

internal fun StringBuilder.appendTestRunIdentity(caseId: String, version: Int, executionId: String, mode: TestRunMode?) {
    append("\nTest case id: ").append(caseId)
    append("\nTest case version: ").append(version)
    append("\nTest execution id: ").append(executionId)
    mode?.let { append("\nTest run mode: ").append(it.name) }
}

data class TestScheduleReceipt(val scheduleId: String, val firstAtMs: Long, val intervalMs: Long)

/** A verification failure outranks a model's success; passing assertions cannot hide a failed task. */
fun testRunResult(summary: RunSummary): String = when {
    summary.outcome == "cancelled" -> "cancelled"
    summary.outcome == "failed" && summary.answerOrReason.orEmpty().startsWith("固定回归") -> "blocked"
    summary.verdict in setOf("fail", "cannot_verify") -> requireNotNull(summary.verdict)
    summary.outcome != null && summary.outcome != "succeeded" -> requireNotNull(summary.outcome)
    summary.judged != null && summary.judged != "done" -> requireNotNull(summary.judged)
    summary.verdict == "pass" -> "pass"
    else -> summary.judged ?: summary.outcome ?: "unknown"
}

data class TestAssertionEvidence(val criterion: String, val status: String, val detail: String?)

data class TestFailureEvidence(val step: String, val detail: String, val screenshot: ByteArray?)

/** Persisted run evidence and reports for the test workspace. */
class TestRunRepository(
    private val store: RunStore,
    private val archiveRoot: File? = null,
    private val executions: (String) -> TestCaseExecutionSnapshot? = { null },
) {
    fun list(): List<RunSummary> = synchronized(RunStore.evidenceLock) {
        val archived = archiveRoot?.listFiles { file -> file.isDirectory && RUN_ID.matches(file.name) }
            .orEmpty().mapNotNull(::readSummary)
        (store.list() + archived).distinctBy { it.id }.sortedByDescending { it.startedAtMs }
    }
    fun testRuns() = list().filter { identity(it.goal) != null }
    fun identity(goal: String): TestRunIdentity? = parseTestRunIdentity(goal)

    internal fun finishedRun(runId: String): RunSummary? = synchronized(RunStore.evidenceLock) {
        if (!RUN_ID.matches(runId)) return@synchronized null
        (store.summary(runId) ?: archiveRoot?.resolve(runId)?.let(::readSummary))
            ?.takeIf { it.endedAtMs != null && identity(it.goal) != null }
    }

    fun deleteRun(runId: String) = synchronized(RunStore.evidenceLock) {
        require(RUN_ID.matches(runId)) { "invalid run id" }
        val summary = store.summary(runId) ?: archiveRoot?.resolve(runId)?.let(::readSummary)
        if (summary == null) return@synchronized
        require(identity(summary.goal) != null) { "not a test run" }
        store.deleteEvidence(runId, archiveRoot)
    }

    fun events(runId: String): List<RunEvent> = if (store.summary(runId) != null) store.events(runId)
        else runCatching { readEvents(archiveDirectory(runId)) }.getOrDefault(emptyList())

    fun screenshot(runId: String, screenshotId: Int): ByteArray? = store.screen(runId, screenshotId)?.readBytes()
        ?: runCatching { File(archiveDirectory(runId), "screens/%04d.jpg".format(screenshotId)).readBytes() }.getOrNull()

    fun environment(run: RunSummary): TestRunEnvironment? =
        identity(run.goal)?.executionId?.let(executions)?.environment
            ?: runCatching {
                REPORT_JSON.decodeFromString<ReportArchiveManifest>(File(archiveDirectory(run.id), "manifest.json").readText()).environment
            }.getOrNull()

    fun assertions(runId: String): List<TestAssertionEvidence> {
        val verification = events(runId).filterIsInstance<RunEvent.Verifier>().lastOrNull() ?: return emptyList()
        val details = runCatching { Json.parseToJsonElement(verification.detailJson) as JsonObject }.getOrNull()
        val checks = details?.get("checks") as? JsonArray ?: return emptyList()
        return checks.mapNotNull { check ->
            val row = check as? JsonObject ?: return@mapNotNull null
            fun field(name: String) = (row[name] as? JsonPrimitive)?.content
            TestAssertionEvidence(field("criterion") ?: return@mapNotNull null, field("status").orEmpty(),
                field("reason") ?: field("quote"))
        }
    }

    fun failureEvidence(runId: String): List<TestFailureEvidence> {
        val timeline = events(runId)
        val results = timeline.filterIsInstance<RunEvent.ToolResult>()
        val failedActivities = timeline.filterIsInstance<RunEvent.Activity>().filter { it.failed }
        return timeline.mapNotNull { event ->
            when {
                event is RunEvent.ToolResult && TestReportCopy.failed(event) &&
                    failedActivities.none { it.step == event.step && it.callId == event.callId } ->
                    Triple("第 ${event.step} 步", TestReportCopy.toolDetail(event), event.screenshotId)
                event is RunEvent.Activity && event.failed -> Triple(
                    "第 ${event.step} 步", TestReportCopy.failure(event.effect) ?: TestReportCopy.action(event.label),
                    results.firstOrNull { it.step == event.step && it.screenshotId != null }?.screenshotId,
                )
                event is RunEvent.Replay && !event.matched -> Triple("回放第 ${event.step} 步", TestReportCopy.replayDetail(event), event.screenshotId)
                event is RunEvent.Verifier && event.verdict != "pass" -> Triple("断言核查", verificationReason(event), verificationScreenshot(event))
                else -> null
            }
        }.takeLast(12).map { (step, detail, screenshotId) -> TestFailureEvidence(step, detail, screenshotId?.let { screenshot(runId, it) }) }
    }

    private fun verificationReason(event: RunEvent.Verifier): String = runCatching {
        val detail = Json.parseToJsonElement(event.detailJson) as JsonObject
        (detail["reason"] as? JsonPrimitive)?.content
    }.getOrNull().orEmpty().ifBlank { "请查看运行过程中的断言记录。" }

    /** Copies a run out of Mika's bounded rolling store so an archived report survives later pruning. */
    fun archive(runId: String): File = synchronized(RunStore.evidenceLock) {
        val root = requireNotNull(archiveRoot) { "report archive directory is not configured" }
        require(RUN_ID.matches(runId)) { "invalid run id" }
        val target = File(root, runId)
        val currentSummary = store.summary(runId)
        if (currentSummary != null) check(store.copyTo(runId, target)) { "Could not archive run evidence" }
        val summary = currentSummary ?: readSummary(target) ?: throw FileNotFoundException("Run is unavailable")
        val meta = ReportArchiveManifest(runId, identity(summary.goal), summary.startedAtMs, environment(summary))
        File(target, "manifest.json").writeText(REPORT_JSON.encodeToString(meta))
        val timeline = if (currentSummary != null) events(runId) else readEvents(target)
        File(target, "report.html").writeText(renderHtml(summary, timeline, target))
        target
    }

    fun exportHtml(runId: String, destination: File): File {
        val directory = refreshArchive(runId)
        val html = File(directory, "report.html")
        if (!html.isFile) {
            val summary = readSummary(directory) ?: throw FileNotFoundException("Archived report is unavailable")
            html.writeText(renderHtml(summary, readEvents(directory), directory))
        }
        destination.parentFile?.mkdirs()
        html.copyTo(destination, overwrite = true)
        return destination
    }

    fun exportZip(runId: String, destination: File): File {
        val directory = refreshArchive(runId)
        if (!File(directory, "report.html").isFile) archive(runId)
        destination.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(destination)).use { zip ->
            directory.walkTopDown().filter { it.isFile && it.canonicalFile != destination.canonicalFile }.forEach { file ->
                val relative = file.relativeTo(directory).invariantSeparatorsPath
                if (relative.split('/').any { it.contains("credential", true) || it.contains("secret", true) || it.contains("password", true) || it.contains("token", true) }) return@forEach
                zip.putNextEntry(ZipEntry(relative))
                zip.write(TestExportRedactor.bytes(relative, file.readBytes()))
                zip.closeEntry()
            }
        }
        return destination
    }

    /** A compact paginated PDF that keeps failed actions and their available screenshots in the document. */
    fun exportPdf(runId: String, destination: File): File {
        val directory = refreshArchive(runId)
        val summary = readSummary(directory) ?: throw FileNotFoundException("Archived report is unavailable")
        val timeline = readEvents(directory)
        destination.parentFile?.mkdirs()
        val document = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f }
        val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; isFakeBoldText = true }
        val pageWidth = 595
        val pageHeight = 842
        val margin = 40f
        var pageNumber = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        fun nextPage() {
            page?.let(document::finishPage)
            pageNumber++
            page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            y = margin
        }
        fun line(text: String, style: Paint = paint) {
            if (page == null) return
            val value = text.ifBlank { " " }
            var offset = 0
            while (offset < value.length) {
                if (y > pageHeight - margin) nextPage()
                val count = style.breakText(value, offset, value.length, true, pageWidth - margin * 2, null).coerceAtLeast(1)
                page?.canvas?.drawText(value.substring(offset, offset + count), margin, y, style)
                y += if (style === heading) 24f else 16f
                offset += count
            }
        }
        fun screenshot(id: Int) {
            val file = File(directory, "screens/%04d.jpg".format(id))
            val bitmap = if (file.isFile) BitmapFactory.decodeFile(file.path) else null
            if (bitmap == null) { line("截图无法读取"); return }
            val maxWidth = pageWidth - margin.toInt() * 2
            val maxHeight = 260
            val scale = minOf(maxWidth.toFloat() / bitmap.width, maxHeight.toFloat() / bitmap.height, 1f)
            val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
            if (y + height > pageHeight - margin) nextPage()
            page?.canvas?.drawBitmap(bitmap, null, android.graphics.RectF(margin, y, margin + width, y + height), paint)
            y += height + 18f
            bitmap.recycle()
        }
        try {
            nextPage()
            line("测试运行报告", heading)
            line("运行编号 ${summary.id}")
            line("结果 ${TestReportCopy.result(summary)} · 模型 ${summary.model} · 步数 ${summary.steps}")
            line("测试任务", heading)
            TestExportRedactor.text(displayTestGoal(summary.goal)).lineSequence().forEach { line(it) }
            environment(summary)?.let { env ->
                line("目标 App：${env.appPackage ?: "未知"} · ${env.appVersion ?: "版本未记录"}")
                line("设备：${env.device}")
                line("工作台：${env.workbenchBuild}")
            } ?: line("测试环境未记录")
            line("验收条件", heading)
            summary.criteria.forEach { line(TestExportRedactor.text(displayTestText(it))) }
            line("执行与后台成本", heading)
            MpRunCosts.report(timeline).forEach { line(it) }
            line("执行过程", heading)
            reportTimeline(timeline).forEach { row ->
                TestExportRedactor.text(displayTestText("${row.title} · ${row.detail}")).lineSequence().forEach { line(it) }
                if (row.failure) {
                    row.screenshotId?.let(::screenshot) ?: line("该步骤截图不可用")
                }
            }
            summary.answerOrReason?.takeIf { it.isNotBlank() && !TestReportCopy.isChinese(it) }?.let { original ->
                line("运行原文", heading)
                TestExportRedactor.text(displayTestText(original)).lineSequence().forEach { line(it) }
            }
            page?.let(document::finishPage)
            page = null
            FileOutputStream(destination).use(document::writeTo)
        } finally {
            page?.let(document::finishPage)
            document.close()
        }
        return destination
    }

    private fun refreshArchive(runId: String): File {
        // Outcome/learning events arrive after the task result. Refresh exports while the live run exists.
        if (store.summary(runId) != null) return archive(runId)
        val directory = archiveDirectory(runId)
        val summary = readSummary(directory) ?: throw FileNotFoundException("Archived report is unavailable")
        File(directory, "report.html").writeText(renderHtml(summary, readEvents(directory), directory))
        return directory
    }

    private fun archiveDirectory(runId: String): File {
        require(Regex("\\d{8}-\\d{6}-[a-z0-9]{6}").matches(runId)) { "invalid run id" }
        return File(requireNotNull(archiveRoot) { "report archive directory is not configured" }, runId)
            .takeIf { it.isDirectory } ?: throw FileNotFoundException("Archived report is unavailable")
    }

    private fun readSummary(directory: File): RunSummary? = runCatching {
        REPORT_JSON.decodeFromString<RunSummary>(File(directory, "run.json").readText())
    }.getOrNull()

    private fun readEvents(directory: File): List<RunEvent> = File(directory, "events.jsonl").takeIf { it.isFile }
        ?.readLines()?.filter(String::isNotBlank)?.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }.orEmpty()

    private data class ReportRow(val atMs: Long, val title: String, val detail: String, val failure: Boolean = false, val screenshotId: Int? = null)

    private fun reportTimeline(events: List<RunEvent>): List<ReportRow> {
        val results = events.filterIsInstance<RunEvent.ToolResult>().filter { it.screenshotId != null }.groupBy { it.step }
        return events.mapNotNull { event ->
            when (event) {
                is RunEvent.Activity -> ReportRow(event.atMs, "步骤记录",
                    listOfNotNull(TestReportCopy.action(event.label), event.target, TestReportCopy.failure(event.effect)).joinToString(" · "),
                    event.failed, results[event.step]?.firstOrNull()?.screenshotId)
                is RunEvent.ToolResult -> ReportRow(event.atMs, "操作结果", TestReportCopy.toolDetail(event), TestReportCopy.failed(event), event.screenshotId)
                is RunEvent.Replay -> ReportRow(event.atMs, "回放", TestReportCopy.replayDetail(event), !event.matched, event.screenshotId)
                is RunEvent.ModelReply -> ReportRow(event.atMs, "模型调用",
                    "第 ${event.step} 步 · ${event.model.orEmpty()} · 输入/输出用量 ${event.inputTokens ?: "未知"}/${event.outputTokens ?: "未知"}")
                is RunEvent.TaskEnded -> {
                    val result = TestReportCopy.status(event.outcome)
                    val detail = event.answerOrReason.takeIf { it.isNotBlank() && TestReportCopy.isChinese(it) }
                    ReportRow(event.atMs, "运行结论", listOfNotNull(result, detail).joinToString(" · "))
                }
                is RunEvent.Criteria -> ReportRow(event.atMs, "验收条件", event.criteria.joinToString(" · "))
                is RunEvent.Verifier -> ReportRow(event.atMs, "断言核查",
                    "${TestReportCopy.status(event.verdict)} · ${verificationReason(event)}", event.verdict != "pass", verificationScreenshot(event))
                else -> null
            }
        }
    }

    private fun renderHtml(summary: RunSummary, events: List<RunEvent>, directory: File): String {
        val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.SIMPLIFIED_CHINESE)
        val rows = reportTimeline(events).joinToString("\n") { row ->
            val screenshotId = row.screenshotId
            val evidence = if (!row.failure) "" else {
                val screenshot = screenshotId?.let { File(directory, "screens/%04d.jpg".format(it)) }
                if (screenshot?.isFile == true) {
                    val id = requireNotNull(screenshotId)
                    val base64 = Base64.getEncoder().encodeToString(screenshot.readBytes())
                    "<a href=\"screens/%04d.jpg\"><img alt=\"失败截图\" src=\"data:image/jpeg;base64,%s\"></a>".format(id, base64)
                } else "该步骤截图不可用"
            }
            "<tr class=\"${if (row.failure) "failure" else ""}\"><td>${dateFormat.format(java.util.Date(row.atMs))}</td><td>${row.title}</td><td>${TestExportRedactor.text(displayTestText(row.detail)).html()}</td><td>$evidence</td></tr>"
        }
        val original = summary.answerOrReason?.takeIf { it.isNotBlank() && !TestReportCopy.isChinese(it) }?.let {
            "<details><summary>运行原文</summary><pre>${TestExportRedactor.text(displayTestText(it)).html()}</pre></details>"
        }.orEmpty()
        return """<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>测试运行报告</title>
<style>body{font:14px system-ui,sans-serif;margin:24px;color:#202124}table{border-collapse:collapse;width:100%}th,td{text-align:left;padding:8px;border-bottom:1px solid #ddd;vertical-align:top}.failure{background:#fff0ee}img{max-width:480px}</style>
<h1>测试运行报告</h1><p>运行编号 ${summary.id.html()} · 结果 ${TestReportCopy.result(summary)} · 模型 ${TestExportRedactor.text(summary.model).html()} · 步数 ${summary.steps}</p>
<h2>测试环境</h2><ul>${environment(summary)?.let { env -> listOfNotNull(env.appPackage, env.appVersion, env.device, env.workbenchBuild).joinToString("") { "<li>${it.html()}</li>" } } ?: "<li>版本或设备未记录</li>"}</ul>
<h2>测试任务</h2><pre>${TestExportRedactor.text(displayTestGoal(summary.goal)).html()}</pre><h2>验收条件</h2><ul>${summary.criteria.joinToString("") { "<li>${TestExportRedactor.text(displayTestText(it)).html()}</li>" }}</ul>
<h2>执行与后台成本</h2><ul>${MpRunCosts.report(events).joinToString("") { "<li>${it.html()}</li>" }}</ul>
<h2>执行过程</h2><table><thead><tr><th>时间</th><th>事件</th><th>详情</th><th>证据</th></tr></thead><tbody>$rows</tbody></table>$original</html>"""
    }

    private fun String.html(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun verificationScreenshot(event: RunEvent.Verifier): Int? = runCatching {
        ((Json.parseToJsonElement(event.detailJson) as? JsonObject)?.get("screenshotId") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    }.getOrNull()

    private companion object {
        val RUN_ID = Regex("\\d{8}-\\d{6}-[a-z0-9]{6}")
        val REPORT_JSON = Json { prettyPrint = true; ignoreUnknownKeys = true; explicitNulls = false }
    }
}

@Serializable
private data class ReportArchiveManifest(val runId: String, val identity: TestRunIdentity?, val startedAtMs: Long, val environment: TestRunEnvironment? = null)

@Serializable
data class TestRunIdentity(val caseId: String, val caseVersion: Int?, val executionId: String?, val mode: TestRunMode? = null)

internal fun TestRunIdentity.matches(snapshot: TestCaseExecutionSnapshot): Boolean =
    executionId == snapshot.executionId && caseId == snapshot.caseId && caseVersion == snapshot.caseVersion && mode == snapshot.mode

internal fun explorationExecutionId(goal: String): String? =
    parseTestRunIdentity(goal)?.takeIf { it.mode == TestRunMode.Exploration }?.executionId

private val TEST_GOAL_FIELDS = Regex("^Test (?:task id|case id|case version|execution id|route id|run mode|exploration target):.*$")
private val INLINE_LOGIN = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}/[^\s\p{IsHan}，。；]+""")
private val LAUNCH_STEP = Regex("""^(\d+\. )phone_launch_app ([A-Za-z0-9_.]+)$""")

internal fun displayTestText(text: String): String = INLINE_LOGIN.replace(text, "已隐藏的登录凭据")

internal fun displayTestGoal(goal: String): String {
    val identity = parseTestRunIdentity(goal) ?: return goal
    return goal.lineSequence().mapNotNull { line ->
        when {
            line.startsWith("Test exploration target: ") -> "目标应用：${line.substringAfter(": ")}"
            line.startsWith("Test run mode: ") -> when (identity.mode) {
                TestRunMode.Exploration -> "执行方式：AI 探索"
                TestRunMode.Regression -> "执行方式：固定回归"
                null -> null
            }
            TEST_GOAL_FIELDS.matches(line) -> null
            line == "Required steps:" -> "执行步骤"
            line == "Assertions to verify:" -> "验收条件"
            line.startsWith("- verify: ") -> "• ${line.removePrefix("- verify: ")}"
            else -> LAUNCH_STEP.replace(line, "$1打开应用 $2")
        }
    }.joinToString("\n").trim().let(::displayTestText)
}

internal fun parseTestRunIdentity(goal: String): TestRunIdentity? {
    val caseId = Regex("(?m)^Test case id: ([a-z0-9-]+)$").find(goal)?.groupValues?.get(1)
        ?: Regex("(?m)^Test task id: ([a-z0-9-]+)$").find(goal)?.groupValues?.get(1)
        ?: return null
    return TestRunIdentity(
        caseId = caseId,
        caseVersion = Regex("(?m)^Test case version: (\\d+)$").find(goal)?.groupValues?.get(1)?.toIntOrNull(),
        mode = Regex("(?m)^Test run mode: (Regression|Exploration)$").findAll(goal).lastOrNull()?.groupValues?.get(1)?.let(TestRunMode::valueOf),
        executionId = Regex("(?m)^Test execution id: ([A-Za-z0-9-]+)$").find(goal)?.groupValues?.get(1),
    )
}
