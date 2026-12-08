package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.access.AppAccessDenied
import com.wangzan101.mika.core.automation.TestLiteralEvidence
import com.wangzan101.mika.core.record.ExplorationIssueKind
import com.wangzan101.mika.core.record.Redactor
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.replay.TestPopupEvidence
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.uistate.DESCRIBED_ELEMENT
import com.wangzan101.mika.core.uistate.DESCRIBED_ROLE
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.UiElement
import com.wangzan101.mika.core.uistate.interfaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Records what happened on the target screen while the agent can still see it. */
internal class ExplorationEvidence(
    private val target: String,
    command: String,
    private val tools: ToolDispatcher,
    private val sink: RunSink,
    private val nextShot: () -> Int,
    private val now: () -> Long,
) {
    private val expectations = expectation.findAll(command).associate {
        val (button, result) = it.destructured
        button.trim().removeSuffix("按钮").trim() to result.trim()
    }
    private val allowsBack = backPermission.containsMatchIn(command)
    private var backTried = false
    private var previousFrame: ByteArray? = null
    private var visiblePopups = emptyList<TestPopupEvidence>()
    private var pageError: String? = null
    private var unresolvedAction: String? = null
    private var transientAlerts = emptySet<String>()

    suspend fun read(): ScreenSnapshot? = try {
        tools.interfaces.peek()
    } catch (_: AppAccessDenied) {
        null
    }

    fun readable(screen: ScreenSnapshot?): Boolean =
        screen != null && screen.hasWindow && !screen.protected &&
            (screen.packageName == target || screen.packageName == null && screen.unreadableApp == target)

    /** 画面不可用时，仍可读取已核实窗口的无障碍内容。 */
    fun captureBlocked(screen: ScreenSnapshot?): Boolean = screen?.captureError != null

    fun remember(frame: ByteArray?) {
        if (frame != null) previousFrame = frame
    }

    suspend fun <T> whileActing(step: Int, action: suspend () -> T): T = coroutineScope {
        val messages = linkedMapOf<String, Pair<ScreenSnapshot?, ByteArray?>>()
        val captureDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val listener = launch(start = CoroutineStart.UNDISPATCHED) {
            tools.interfaces.transientMessages().take(12).collect { event ->
                val text = event.text?.takeIf { it.isNotBlank() } ?: return@collect
                if (event.packageName != target || text in messages || messages.size >= 4 ||
                    (event.type != "toast" && !errorMessage(text))
                ) return@collect
                messages[text] = null to null
                val screen = read()
                val image = if (readable(screen)) capture(requireNotNull(screen)) else null
                messages[text] = screen to image
                captureDone.complete(Unit)
            }
        }
        try {
            action().also {
                if (messages.isNotEmpty()) withTimeoutOrNull(300) { captureDone.await() }
            }
        } finally {
            listener.cancelAndJoin()
            transientAlerts = messages.keys.toSet()
            for ((text, evidence) in messages) {
                val (screen, frame) = evidence
                issue(step, if (errorMessage(text)) ExplorationIssueKind.Error else ExplorationIssueKind.UnexpectedPopup,
                    text, screen = screen, frame = frame, refreshFrame = false)
            }
        }
    }

    suspend fun observe(
        step: Int,
        screen: ScreenSnapshot?,
        action: String? = null,
        before: ScreenSnapshot? = null,
        changed: Boolean? = null,
        frame: ByteArray? = null,
        onExpectedPageVerified: (String) -> Unit = {},
    ): TaskState.Failed? {
        if (!readable(screen)) return null
        val current = requireNotNull(screen)
        val popups = popupList(current)
        val expected = expectations[action]
        for (popup in popups.filter { candidate -> visiblePopups.none { it.samePopup(candidate) } }) {
            val actual = popup.text.distinct().take(4).joinToString(" · ").ifBlank { "检测到弹窗，内容无法读取" }
            if (popup.text.any { it in transientAlerts }) continue
            if (expected != null && popup.readable && TestLiteralEvidence.contains(expected, popup.text)) continue
            val isError = popup.text.any(::errorMessage)
            issue(step, if (isError) ExplorationIssueKind.Error else ExplorationIssueKind.UnexpectedPopup,
                actual, screen = current, frame = frame)
        }
        visiblePopups = popups

        val oldText = texts(before)
        val actualText = texts(current)
        val error = actualText.firstOrNull { it !in oldText && definiteError.containsMatchIn(it) &&
            !exampleText.containsMatchIn(it) && popups.none { popup -> it in popup.text } }
        if (error != null && error != pageError && error !in transientAlerts) {
            issue(step, ExplorationIssueKind.Error, error, screen = current, frame = frame)
        }
        pageError = error ?: pageError?.takeIf { it in actualText }

        if (expected != null) {
            val started = now()
            val matchesNow = TestLiteralEvidence.contains(expected, actualText)
            val latest = if (matchesNow) current else recheck()
            val after = texts(latest)
            val matched = matchesNow || TestLiteralEvidence.contains(expected, after)
            val shot = (if (matchesNow) frame else null)
                ?.let { save(it) } ?: latest?.takeIf(::readable)?.let { capture(it)?.let { bytes -> save(bytes) } }
            val verdict = when {
                matched -> "pass"
                after.isEmpty() -> "cannot_verify"
                else -> "fail"
            }
            val detail = when (verdict) {
                "pass" -> "当前页面已出现预期文字"
                "fail" -> "未见预期文字 · ${after.take(6).joinToString(" · ")}"
                else -> "无法读取目标页面或弹窗内容"
            }
            sink.event(RunEvent.AssertionStep(now(), step, "explore-page-$step",
                "确认出现「${safe(expected)}」", verdict, safe(detail), (now() - started).coerceAtLeast(0), shot,
                screenshotNote = "未取得可确认归属的核查时截图".takeIf { shot == null }))
            if (!matched) {
                val readable = after.isNotEmpty()
                val reason = if (readable) after.take(6).joinToString(" · ") else "无法读取目标页面或弹窗内容"
                issue(step, if (readable) ExplorationIssueKind.Mismatch else ExplorationIssueKind.CannotVerify,
                    reason, expected, latest, blocked = true)
                return TaskState.Failed(
                    if (readable) "第 $step 步与预期不符，请查看异常截图。" else "第 $step 步无法验证，请查看运行报告。",
                    if (readable) FailKind.Guard else FailKind.Environment,
                    code = FailureCode.TestWindowUnverified.takeUnless { readable },
                )
            }
            if (before?.changedDuringRead == false && latest?.changedDuringRead == false &&
                !TestLiteralEvidence.contains(expected, oldText)
            ) onExpectedPageVerified(safe(expected))
        } else if (action != null && criticalAction.containsMatchIn(action) && error == null &&
            transientAlerts.none(::errorMessage) && popups.none { popup -> popup.text.any(::errorMessage) } &&
            (changed != true || actualText == oldText)
        ) {
            val latest = recheck()
            val after = texts(latest)
            if (after.isEmpty() || after == oldText) {
                issue(step, ExplorationIssueKind.CannotVerify, "点击「$action」后无法确认业务结果",
                    screen = latest)
                unresolvedAction = action
            } else if (after != actualText || popupList(latest) != popups) {
                observe(step, latest, before = current)
            }
        }
        remember(frame)
        transientAlerts = emptySet()
        return null
    }

    fun isUnverifiedRepeat(action: UiElement?): Boolean =
        unresolvedAction != null && action?.name == unresolvedAction

    fun isBusinessAction(action: String): Boolean = criticalAction.containsMatchIn(action)

    fun normalizeTapTarget(tool: String, args: JsonObject): JsonObject {
        val description = (args[DESCRIBED_ELEMENT] as? JsonPrimitive)?.contentOrNull?.trim()
        val ref = (args["ref"] as? JsonPrimitive)?.contentOrNull
        val snapshotId = (args["snapshotId"] as? JsonPrimitive)?.contentOrNull
        if (description.isNullOrEmpty() || ref.isNullOrBlank() || snapshotId.isNullOrBlank() || "x" in args || "y" in args) {
            return args
        }
        val element = tools.interfaces.snapshotFor(tools.declared(tool), args)?.takeIf(::readable)
            ?.elements?.singleOrNull { it.ref == ref } ?: return args
        val role = (args[DESCRIBED_ROLE] as? JsonPrimitive)?.contentOrNull?.trim()
        if (element.secret || element.name.trim() != description || (DESCRIBED_ROLE in args && !element.role.equals(role, ignoreCase = true))) {
            return args
        }
        return JsonObject(args - setOf(DESCRIBED_ELEMENT, DESCRIBED_ROLE))
    }

    fun tapTarget(tool: String, args: JsonObject, before: ScreenSnapshot?): UiElement? {
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val ref = (aim.args["ref"] as? JsonPrimitive)?.contentOrNull
        if (ref != null) {
            val cited = aim.aimed?.elements?.firstOrNull { it.ref == ref }
            return if (cited == null) before?.elements?.firstOrNull { it.ref == ref }
            else before?.elements?.singleOrNull { it.name == cited.name && it.bounds == cited.bounds }
        }
        val desc = (args["element"] as? JsonPrimitive)?.contentOrNull
        if (!desc.isNullOrBlank()) return before?.elements?.singleOrNull { it.name == desc && it.clickable }
        val x = (aim.args["x"] as? JsonPrimitive)?.intOrNull ?: return null
        val y = (aim.args["y"] as? JsonPrimitive)?.intOrNull ?: return null
        return before?.elements?.filter { it.bounds.size == 4 && x in it.bounds[0] until it.bounds[2] &&
            y in it.bounds[1] until it.bounds[3] }?.minWithOrNull(
            compareByDescending<UiElement> { it.clickable }.thenBy { (it.bounds[2] - it.bounds[0]) * (it.bounds[3] - it.bounds[1]) },
        )
    }

    suspend fun blockedByPopup(step: Int, verb: Verb?, action: UiElement?, screen: ScreenSnapshot): TaskState.Failed? {
        val popup = popupList(screen).firstOrNull { candidate ->
            if (!candidate.modal) action != null && candidate.blocks(action)
            else action == null || candidate.blocks(action)
        } ?: return null
        if (verb == Verb.Back && allowsBack && !backTried) {
            backTried = true
            return null
        }
        val latest = waitForPopup(screen, popup)
        if (readable(latest) && popupList(latest).none(popup::samePopup)) return null
        val reason = if (readable(latest)) "弹窗持续遮挡下一步" else "弹窗出现后无法核实目标窗口"
        issue(step, ExplorationIssueKind.PopupBlocked, reason, screen = latest, blocked = true)
        return TaskState.Failed(reason, FailKind.Guard)
    }

    private suspend fun waitForPopup(screen: ScreenSnapshot, popup: TestPopupEvidence): ScreenSnapshot? {
        var current = screen
        repeat(4) {
            if (popupList(current).none(popup::samePopup)) return current
            delay(500)
            current = read() ?: return null
        }
        return current
    }

    suspend fun issue(
        step: Int,
        kind: ExplorationIssueKind,
        actual: String,
        expected: String? = null,
        screen: ScreenSnapshot? = null,
        frame: ByteArray? = null,
        blocked: Boolean = false,
        refreshFrame: Boolean = true,
    ) {
        val captured = if (readable(screen)) frame ?: if (refreshFrame) capture(requireNotNull(screen)) else null else null
        val screenshot = captured?.let { save(it) }
        val before = if (screenshot == null) previousFrame?.let { save(it) } else null
        val note = when {
            screenshot != null -> null
            captured != null -> "现场截图保存失败"
            screen?.protected == true -> "目标窗口受系统保护，无法截图"
            !readable(screen) -> "目标窗口无法确认，未取得现场截图"
            captureBlocked(screen) -> "目标应用画面不可用，未取得现场截图"
            else -> "现场已变化或系统未提供截图"
        }
        sink.event(RunEvent.ExplorationIssue(now(), step, kind, safe(actual), expected?.let(::safe), screenshot, before, note, blocked))
    }

    private suspend fun save(frame: ByteArray): Int? {
        val id = nextShot()
        return id.takeIf { withContext(Dispatchers.IO) { sink.evidence(id, frame) } }
    }

    suspend fun capture(screen: ScreenSnapshot, sameGeometry: ((ScreenSnapshot) -> Boolean)? = null): ByteArray? {
        val frame = try {
            tools.interfaces.evidenceFrame()
        } catch (_: AppAccessDenied) {
            null
        } ?: return null
        val after = read() ?: return null
        return frame.takeIf {
            readable(after) && texts(screen) == texts(after) &&
                (sameGeometry == null || sameGeometry(after)) &&
                popupList(screen).map { it.id to it.text } == popupList(after).map { it.id to it.text }
        }
    }

    private suspend fun recheck(): ScreenSnapshot? {
        delay(1_500)
        return read()
    }

    fun popupList(screen: ScreenSnapshot?): List<TestPopupEvidence> =
        if (readable(screen)) TestPopupEvidence.read(requireNotNull(screen)).filter { it.owner == target } else emptyList()

    private fun texts(screen: ScreenSnapshot?): List<String> {
        if (!readable(screen)) return emptyList()
        val value = requireNotNull(screen)
        return (value.elements.filterNot { it.editable || it.secret || it.hint }.map { it.name } +
            popupList(screen).flatMap { it.text }).filter(String::isNotBlank).distinct()
    }

    private fun errorMessage(value: String) = !exampleText.containsMatchIn(value) && errorText.containsMatchIn(value)

    private fun safe(value: String) = Redactor.text(value).take(600)

    private companion object {
        val expectation = Regex("""(?:点击|点按|点)[「『“"']?([^「」『』“”"'，。；、\n]{1,40}?)[」』”"']?(?:按钮)?后[，, ]*(?:应当|应该|应|必须)(?:进入|显示|出现|看到)[「『“"']?([^「」『』“”"'，。；、\n]{1,60})""")
        val backPermission = Regex("""(?:^|[。；;，,\n])\s*(?:明确)?(?:允许|可以)(?:使用)?(?:系统)?返回(?:键)?关闭弹窗""")
        val criticalAction = Regex("登录|登陆|提交|保存|创建|支付|付款|下单|^(确认|确定|同意|退回|撤回|驳回|批准|通过|拒绝|审批同意|审批通过)$|sign in|log in|submit|save|create|checkout", RegexOption.IGNORE_CASE)
        val exampleText = Regex("失败记录|失败次数|错误日志|错误说明|失败说明|失败示例|错误示例|error log", RegexOption.IGNORE_CASE)
        val definiteError = Regex("账号.{0,8}(锁定|冻结)|密码.{0,8}(错误|有误)|登录失败|提交失败|保存失败|创建失败|同步失败|操作失败|支付失败|网络异常|请求失败|系统错误|服务异常|服务器错误")
        val errorText = Regex(definiteError.pattern + """|\b(error|failed|failure)\b""", RegexOption.IGNORE_CASE)
    }
}
