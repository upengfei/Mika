package com.wangzan101.mika.testworkspace

import com.wangzan101.mika.core.automation.TestAssertionSpec
import com.wangzan101.mika.core.automation.TestAssertionKind
import com.wangzan101.mika.core.automation.TestModelPolicy
import com.wangzan101.mika.core.automation.TestStepSpec
import com.wangzan101.mika.core.automation.TestTaskContract
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.ExplorationIssueKind
import com.wangzan101.mika.record.RunStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class TestExecutionServiceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun restartUsesANewExecutionForTheOriginalExploration() {
        val repository = TestCaseRepository(tmp.root.resolve("cases.json"))
        val environment = TestRunEnvironment("com.example.target", "1#1", "test device", "test build")
        val contract = TestTaskContract(id = "explore-login", command = "检查登录",
            targetApp = environment.appPackage, modelPolicy = TestModelPolicy("fixed", "p1"))
        var goal = ""
        val service = TestExecutionService { text, _ -> goal = text }
        val original = service.start(contract, mode = TestRunMode.Exploration, explorationStepLimit = 75) {
            repository.recordExploration(TestCaseRepository.DEFAULT_PROJECT, contract, it, environment)
        }
        val originalSnapshot = requireNotNull(repository.execution(original.executionId))

        val restarted = service.restart(originalSnapshot, "chat") {
            repository.recordRestart(originalSnapshot, it, environment)
        }
        val snapshot = requireNotNull(repository.execution(restarted.executionId))
        assertFalse(original.executionId == restarted.executionId)
        assertTrue(parseTestRunIdentity(goal)?.matches(snapshot) == true)
        assertEquals(originalSnapshot.contract, snapshot.contract)
        assertEquals(TestRunMode.Exploration, snapshot.mode)
        assertEquals(75, snapshot.explorationStepLimit)
        assertEquals(originalSnapshot, repository.execution(original.executionId))
    }

    @Test fun explorationDefaultsTo50AndRejectsOutOfRangeLimits() {
        var dispatches = 0
        val service = TestExecutionService { _, _ -> dispatches++ }
        val contract = TestTaskContract(id = "explore-login", command = "检查登录",
            targetApp = "com.example.target", modelPolicy = TestModelPolicy("fixed", "p1"))

        assertEquals(50, service.start(contract, mode = TestRunMode.Exploration).explorationStepLimit)
        for (limit in listOf(0, 501)) {
            val result = runCatching { service.start(contract, mode = TestRunMode.Exploration, explorationStepLimit = limit) }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(1, dispatches)
    }

    @Test fun testChatShowsChineseStepsAndHidesIdentifiersAndInlineCredentials() {
        val goal = """
            重新开始：使用 tester@example.com/fakepassword 登录

            Required steps:
            1. phone_launch_app com.example.target

            Test case id: check
            Test execution id: old-execution
            Test run mode: Exploration
            Test exploration target: com.example.target
            Assertions to verify:
            - verify: 登录成功
        """.trimIndent()
        val display = displayTestGoal(goal)
        assertTrue(display.contains("1. 打开应用 com.example.target"))
        assertTrue(display.contains("执行方式：AI 探索"))
        assertTrue(display.contains("验收条件\n• 登录成功"))
        assertFalse(display.contains("old-execution"))
        assertFalse(display.contains("fakepassword"))
        assertEquals("old-execution", parseTestRunIdentity(goal)?.executionId)
    }

    @Test fun exportedReportDescribesLaunchFailureInChinese() {
        val store = com.wangzan101.mika.record.RunStore(tmp.root.resolve("files"), { null }, 30, { 1_760_000_000_000L }, { it })
        val handle = store.open("检查登录\nTest case id: check\nTest run mode: Exploration")
        handle.event(com.wangzan101.mika.core.record.RunEvent.ToolResult(2, 1, "phone_launch_app",
            """{"ok":false,"error":"app_not_in_front"}""", null, null))
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskEnded(3, "failed", "应用未打开"))
        handle.close()

        val reports = TestRunRepository(store, tmp.root.resolve("archive"))
        val html = reports.exportHtml(handle.runId, tmp.root.resolve("report.html")).readText()
        assertTrue(html.contains("测试运行报告"))
        assertTrue(html.contains("执行方式：AI 探索"))
        assertTrue(html.contains("第 1 步 · 打开应用 · 目标应用未出现在测试虚拟屏"))
        assertTrue(reports.failureEvidence(handle.runId).single().detail.contains("目标应用未出现在测试虚拟屏"))
        assertFalse(html.contains("app_not_in_front"))
        assertFalse(html.contains("Test run mode"))
    }

    @Test fun completedExplorationKeepsAnErrorPopupAndItsScreenshotInTheReport() {
        val store = RunStore(tmp.root.resolve("files"), { null }, 30, { 1_760_000_000_000L }, { it })
        val handle = store.open("探索保存\nTest case id: save\nTest run mode: Exploration")
        val screenshot = byteArrayOf(1, 2, 3)
        assertTrue(handle.evidence(9, screenshot))
        handle.event(RunEvent.ExplorationIssue(2, 1, ExplorationIssueKind.Error, "保存失败", screenshotId = 9))
        (10..18).forEach { id -> handle.media(id, byteArrayOf(4)) }
        handle.event(RunEvent.TaskEnded(3, "succeeded", "已继续探索"))
        handle.close()

        val reports = TestRunRepository(store, tmp.root.resolve("archive"))
        val evidence = reports.failureEvidence(handle.runId).single()
        assertTrue(evidence.detail.contains("保存失败"))
        assertArrayEquals(screenshot, evidence.screenshot)
        val html = reports.exportHtml(handle.runId, tmp.root.resolve("report.html")).readText()
        assertTrue(html.contains("探索错误"))
        assertTrue(html.contains("screens/0009.jpg"))
    }

    @Test fun reportIncludesNormalStepAndVisualWarningScreenshots() {
        val store = RunStore(tmp.root.resolve("files"), { null }, 30, { 1_760_000_000_000L }, { it })
        val run = store.open("检查表单\nTest case id: form\nTest run mode: Exploration")
        assertTrue(run.evidence(1, byteArrayOf(1)))
        assertTrue(run.evidence(2, byteArrayOf(2)))
        run.event(RunEvent.TestStepReview(1, 1, "open", "打开应用", "observed", "clear", "表单正常显示", 1))
        run.event(RunEvent.TestStepReview(2, 2, "save", "点击保存", "unchanged", "issue", "提示遮挡输入框", 2, 1))
        run.close()

        val reports = TestRunRepository(store, tmp.root.resolve("archive"))
        val html = reports.exportHtml(run.runId, tmp.root.resolve("visual.html")).readText()
        assertTrue(html.contains("画面未发现明显异常"))
        assertTrue(html.contains("画面异常"))
        assertTrue(html.contains("screens/0001.jpg"))
        assertTrue(html.contains("screens/0002.jpg"))
        assertTrue(html.contains("操作前截图"))
        assertArrayEquals(byteArrayOf(2), reports.failureEvidence(run.runId).single().screenshot)
    }

    @Test fun exportedReportRefreshesBackgroundUsageAfterInitialArchive() = kotlinx.coroutines.runBlocking {
        val store = com.wangzan101.mika.record.RunStore(tmp.root.resolve("files"), { null }, 30, { 1_760_000_000_000L }, { it })
        val handle = store.open("检查页面\nTest case id: check\nTest case version: 1")
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskStarted(1, "检查页面", "model"))
        MpRunCosts.measure("execution", write = { handle.event(it) }) { }
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskEnded(2, "succeeded", "已完成"))
        handle.close()
        val repository = TestRunRepository(store, tmp.root.resolve("archive"))
        repository.archive(handle.runId)
        MpRunCosts.measure("learning", write = { store.append(handle.runId, it) }) {
            kotlinx.coroutines.currentCoroutineContext()[com.wangzan101.mika.core.usage.RunUsageTally]!!.add(com.wangzan101.mika.core.model.Usage(123, 45, 10), 1)
        }
        val html = repository.exportHtml(handle.runId, tmp.root.resolve("report.html")).readText()
        assertTrue(html.contains("后台学习："))
        assertTrue(html.contains("123/45/10"))
        val zip = repository.exportZip(handle.runId, tmp.root.resolve("report.zip"))
        val entries = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(zip.inputStream()).use { z ->
            while (true) {
                val entry = z.nextEntry ?: break
                entries[entry.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        val events = entries.getValue("events.jsonl").lines().filter { it.isNotBlank() }.map { com.wangzan101.mika.core.record.RunEvent.decode(it) }
        assertEquals(123L, MpRunCosts.rows(events).first { it.phase == "learning" }.inputTokens)
        assertTrue(entries.getValue("report.html").contains("123/45/10"))
        assertFalse(TestExportRedactor.text("{\"inputTokens\":123,\"apiToken\":123}").contains("\"apiToken\":123"))
    }

    @Test fun startsTaskServiceWithContractCommandAndSteps() {
        var receivedGoal = ""
        var receivedConversation: String? = null
        val service = TestExecutionService { goal, conversation ->
            receivedGoal = goal
            receivedConversation = conversation
        }
        val contract = TestTaskContract(
            id = "checkout",
            command = "完成支付测试",
            steps = listOf(TestStepSpec("open", "打开商品详情")),
            assertions = listOf(TestAssertionSpec("payment", TestAssertionKind.HARD, "交易成功")),
            modelPolicy = TestModelPolicy("fixed", "p1"),
        )

        val receipt = service.start(contract, "conversation-1")

        assertEquals("conversation-1", receivedConversation)
        assertTrue(receivedGoal.contains("完成支付测试"))
        assertTrue(receivedGoal.contains("打开商品详情"))
        assertTrue(receivedGoal.contains("Test case id: checkout"))
        assertTrue(receivedGoal.contains("Test case version: 1"))
        assertTrue(receivedGoal.contains("Test execution id: ${receipt.executionId}"))
        assertEquals("checkout", receipt.taskId)
        assertTrue(receipt.executionId.isNotBlank())
    }

    @Test fun strictRegressionKeepsRevisionAndPersistsReceiptBeforeDispatch() {
        var prepared: TestExecutionReceipt? = null
        var receivedGoal: String? = null
        val service = TestExecutionService { goal, _ ->
            assertTrue(prepared != null)
            receivedGoal = goal
        }
        val contract = TestTaskContract(id = "settings", command = "检查通知设置", modelPolicy = TestModelPolicy("fixed", "p1"))
        val receipt = service.start(contract, caseVersion = 3, mode = TestRunMode.Regression) { prepared = it }

        val identity = parseTestRunIdentity(requireNotNull(receivedGoal))
        assertEquals(TestRunMode.Regression, identity?.mode)
        assertEquals(3, identity?.caseVersion)
        assertEquals(receipt.executionId, identity?.executionId)
    }

    @Test fun structuredCaseKeepsSelectorsThroughYamlExport() {
        val contract = TestTaskContract(
            id = "settings", command = "复验设置", targetApp = "com.example.settings",
            modelPolicy = TestModelPolicy("fixed", "p1"),
            steps = listOf(
                TestStepSpec("open", "打开应用", uiAction = com.wangzan101.mika.core.automation.TestUiAction.Open),
                TestStepSpec("switch", "切换通知", uiAction = com.wangzan101.mika.core.automation.TestUiAction.Tap,
                    resourceId = "com.example.settings:id/notifications", beforeText = "设置"),
                TestStepSpec("reopen", "重新打开", uiAction = com.wangzan101.mika.core.automation.TestUiAction.Reopen),
            ),
        )
        val yaml = com.wangzan101.mika.core.automation.TestTaskContracts.encode(contract, com.wangzan101.mika.core.automation.TestTaskFormat.YAML)
        assertEquals(contract, com.wangzan101.mika.core.automation.TestTaskContracts.parse(yaml))
    }

    @Test fun schedulesContractUsingConfiguredInterval() {
        var scheduled: List<Any?> = emptyList()
        val service = TestExecutionService(
            startTask = { _, _ -> },
            scheduleTask = { id, conversation, goal, at, interval -> scheduled = listOf(id, conversation, goal, at, interval) },
        )
        val contract = TestTaskContract(
            id = "smoke",
            command = "检查首页",
            modelPolicy = TestModelPolicy("fixed", "p1"),
            schedule = com.wangzan101.mika.core.automation.TestScheduleSpec(15),
        )

        val receipt = service.schedule(contract, "conversation-1", 1_000L)

        assertEquals("test-smoke", scheduled[0])
        assertEquals("conversation-1", scheduled[1])
        assertEquals(1_000L, scheduled[3])
        assertEquals(900_000L, scheduled[4])
        assertTrue((scheduled[2] as String).contains("Test case id: smoke"))
        assertEquals("test-smoke", receipt.scheduleId)
    }

    @Test fun extractsCaseIdentityFromPersistedRunGoal() {
        val identity = parseTestRunIdentity("Open shop\nTest case id: checkout\nTest case version: 4\nTest execution id: 6c0b7c00-2e1a-4c16-9f0f-402568ec7a71")
        assertEquals("checkout", identity?.caseId)
        assertEquals(4, identity?.caseVersion)
        assertEquals("6c0b7c00-2e1a-4c16-9f0f-402568ec7a71", identity?.executionId)
    }

    @Test fun archivedReportAndZipKeepEvidenceAfterRunStoreRotation() {
        var clock = 1_760_000_000_000L
        val store = com.wangzan101.mika.record.RunStore(tmp.root.resolve("runs"), { null }, 1, { clock }, { it })
        val handle = store.open("Test case id: checkout\nTest case version: 3")
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskStarted(clock, "Test case id: checkout", "model"))
        handle.event(com.wangzan101.mika.core.record.RunEvent.Activity(clock + 1, 1, "act", "Tap <Buy>", failed = true))
        handle.event(com.wangzan101.mika.core.record.RunEvent.ToolResult(clock + 2, 1, "phone_tap", "{\"error\":\"not found\",\"sandboxPassword\":\"sandbox-secret-123\"}", false, 7))
        handle.media(7, byteArrayOf(1, 2, 3))
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskEnded(clock + 3, "failed", "Could not find <Buy>"))
        handle.close()
        val repository = TestRunRepository(store, File(tmp.root, "reports"))

        val archived = repository.archive(handle.runId)
        val html = File(archived, "report.html").readText()
        clock += 1_000
        store.open("later").close()
        val zip = repository.exportZip(handle.runId, File(tmp.root, "checkout.zip"))
        val entries = ZipInputStream(zip.inputStream()).use { input ->
            buildMap { while (true) { val entry = input.nextEntry ?: break; put(entry.name, input.readBytes()) } }
        }

        assertTrue(html.contains("&lt;Buy&gt;"))
        assertFalse(html.contains("<Buy>"))
        assertTrue(html.contains("screens/0007.jpg"))
        assertTrue(html.contains("data:image/jpeg;base64,AQID"))
        assertTrue(entries.containsKey("run.json"))
        assertTrue(entries.containsKey("events.jsonl"))
        assertArrayEquals(byteArrayOf(1, 2, 3), entries["screens/0007.jpg"])
        val exportedText = entries.filterKeys { it !in setOf("screens/0007.jpg") }.values
            .joinToString("\n") { it.toString(Charsets.UTF_8) }
        assertFalse("sandbox secrets must not leave in report exports", exportedText.contains("sandbox-secret-123"))
        assertTrue("report archive survives RunStore pruning", archived.resolve("events.jsonl").isFile)
    }

    @Test fun deletesBothRunCopiesAndKeepsOtherRunsAndExportedFiles() {
        val files = tmp.root.resolve("files")
        val external = tmp.root.resolve("external")
        val archive = files.resolve("test-reports")
        var clock = 1_760_000_000_000L
        val store = RunStore(files, { external }, 2, { clock }, { it })
        val reports = TestRunRepository(store, archive)

        fun run(): String {
            clock += 1_000
            return store.open("Test case id: check").use { handle ->
                handle.event(RunEvent.TaskStarted(clock, "检查页面", "model"))
                handle.media(1, byteArrayOf(1, 2, 3))
                handle.event(RunEvent.TaskEnded(clock + 1, "failed", "测试失败"))
                handle.runId
            }.also(store::mirrorToExternal)
        }

        val archivedOnly = run()
        val current = run()
        val keep = run()
        val export = reports.exportZip(current, tmp.root.resolve("export.zip"))
        assertTrue(store.summary(archivedOnly) == null)
        assertTrue(archive.resolve(archivedOnly).isDirectory)
        assertTrue(external.resolve("runs/$current").isDirectory)

        reports.deleteRun(current)
        reports.deleteRun(archivedOnly)
        store.mirrorToExternal(current)

        assertEquals(listOf(keep), reports.testRuns().map { it.id })
        assertFalse(files.resolve("runs/$current").exists())
        assertFalse(archive.resolve(current).exists())
        assertFalse(archive.resolve(archivedOnly).exists())
        assertFalse(external.resolve("runs/$current").exists())
        assertTrue(reports.events(current).isEmpty())
        assertTrue(reports.screenshot(current, 1) == null)
        assertTrue(export.isFile)
    }

    @Test fun reportUsesAssertionVerdictAndIncludesVerificationFailureScreenshot() {
        val store = com.wangzan101.mika.record.RunStore(tmp.root, { null }, 30, { 1_760_000_000_000L }, { it })
        val handle = store.open("Test case id: checked\nTest case version: 1")
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskEnded(2, "succeeded", "模型说完成"))
        handle.event(com.wangzan101.mika.core.record.RunEvent.Verifier(3, "fail", """{"reason":"金额不匹配","screenshotId":999999}"""))
        handle.media(999999, byteArrayOf(1, 2, 3))
        handle.event(com.wangzan101.mika.core.record.RunEvent.OutcomeJudged(4, "done", "模型认为完成"))
        handle.close()
        val reports = TestRunRepository(store, File(tmp.root, "reports"))
        val html = reports.archive(handle.runId).resolve("report.html").readText()
        assertTrue(html.contains("结果 失败"))
        assertTrue(html.contains("金额不匹配"))
        assertTrue(html.contains("screens/999999.jpg"))
        assertTrue(html.contains("data:image/jpeg;base64,AQID"))
    }

    @Test fun passingAssertionsCannotTurnAnIncompleteOrFailedTaskIntoAPass() {
        val summary = com.wangzan101.mika.core.record.RunSummary("id", "goal", startedAtMs = 1, outcome = "succeeded", judged = "partial", verdict = "pass")
        assertEquals("partial", testRunResult(summary))
        assertEquals("failed", testRunResult(summary.copy(outcome = "failed", judged = "done")))
        assertEquals("no_assertions", testRunResult(summary.copy(outcome = "succeeded", verdict = "no_assertions")))
        assertEquals("failed", testRunResult(summary.copy(outcome = "failed", verdict = "no_assertions", judged = null)))
        assertEquals("fail", testRunResult(summary.copy(verdict = "fail", judged = "done")))
        assertEquals("cannot_verify", testRunResult(summary.copy(verdict = "cannot_verify", judged = "done")))
    }

    @Test fun explorationWithoutAssertionsDoesNotReportAnAssertionFailure() {
        val store = com.wangzan101.mika.record.RunStore(tmp.root.resolve("files"), { null }, 30, { 1_760_000_000_000L }, { it })
        val handle = store.open("探索工作台\nTest case id: explore\nTest run mode: Exploration")
        handle.event(com.wangzan101.mika.core.record.RunEvent.TaskEnded(2, "succeeded", "已探索 6 步"))
        handle.event(com.wangzan101.mika.core.record.RunEvent.Verifier(3, "no_assertions", "{}"))
        handle.event(com.wangzan101.mika.core.record.RunEvent.OutcomeJudged(4, "done", "模型认为完成"))
        handle.close()

        val reports = TestRunRepository(store, tmp.root.resolve("archive"))
        assertTrue(reports.failureEvidence(handle.runId).isEmpty())
    }
}
