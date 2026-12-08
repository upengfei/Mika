package com.wangzan101.mika.core.replay

import com.wangzan101.mika.core.access.AppAccessDenied
import com.wangzan101.mika.core.automation.TestAssertionKind
import com.wangzan101.mika.core.automation.TestAssertionSpec
import com.wangzan101.mika.core.automation.TestLiteralEvidence
import com.wangzan101.mika.core.automation.TestPopupExpectation
import com.wangzan101.mika.core.action.ActionExecutor
import com.wangzan101.mika.core.action.ActionOutcome
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.record.Redactor
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.UiElement
import com.wangzan101.mika.core.uistate.interfaces
import com.wangzan101.mika.core.tool.ToolDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.hypot
import com.wangzan101.mika.core.tool.Verb

sealed interface ReplayOutcome {
    /** 走完(或核对通过)的步数。 */
    val done: Int

    data class Completed(override val done: Int) : ReplayOutcome
    /**
     * [executed]:第 done+1 步真的执行了(界面可能已经动过);执行前就被拒的(参数、链接、编号过期、App 被占等)为 false。
     * [error] 是那一步工具结果的错误码,交还时一并告诉模型。
     */
    data class Diverged(
        override val done: Int, val expected: String, val seen: String, val executed: Boolean = false, val error: String? = null,
    ) : ReplayOutcome
    /** 下一步是不可逆操作(或判不清),停在它之前交还模型走正常确认流程。 */
    data class StoppedForConfirmation(override val done: Int) : ReplayOutcome
}

/**
 * 不调模型地照路线一步步做。每步:锁屏关卡 → 读屏 → 轻量核对(前台包名、动作前锚点、选择器唯一命中)→
 * 经 [ActionExecutor] 执行(守卫一有提示就停;不可逆或判不清都停,回放从不认为用户已同意)→ 核对动作后的变化。
 * 任何一处对不上就停,交还模型。输入的字只来自路线里的固定文字和本次原话里的槽值。
 */
class Replayer(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val gate: suspend () -> Unit,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var seq = 0

    suspend fun run(choice: RouteChoice): ReplayOutcome {
        val steps = choice.route.steps
        val total = steps.size
        fun event(i: Int, matched: Boolean, detail: String) =
            emit(RunEvent.Replay(clock(), choice.route.id, i + 1, total, matched, Redactor.text(detail)))

        var allowedPopups = emptyList<TestAssertionSpec>()
        val observedPopups = mutableSetOf<TestPopupEvidence>()
        for ((i, step) in steps.withIndex()) {
            fun diverged(why: String, seen: String, executed: Boolean = false, error: String? = null): ReplayOutcome {
                event(i, false, why)
                return ReplayOutcome.Diverged(i, describe(step, choice.slots) + " ($why)", seen, executed, error)
            }
            val checkpoints = choice.checkpoints[i].orEmpty()
            val popupRules = checkpoints.filter { it.popup == TestPopupExpectation.Required || it.popup == TestPopupExpectation.Allowed }
            var beforePopups = emptyList<TestPopupEvidence>()
            suspend fun checkPage(): ReplayOutcome.Diverged? {
                if (checkpoints.isEmpty()) return null
                val pkg = requireNotNull(step.after.packageName)
                val popupVerdicts = verifyPopupCheckpoints(i + 1, checkpoints.filter { it.popup != null }, pkg, beforePopups)
                checkpoints.firstOrNull { it.required && popupVerdicts[it.id] == "fail" }?.let {
                    return ReplayOutcome.Diverged(i + 1, it.description, "", error = "fail")
                }
                for (assertion in checkpoints) {
                    val verdict = popupVerdicts[assertion.id] ?: verifyCheckpoint(i + 1, assertion, pkg)
                    if (assertion.required && verdict != "pass") {
                        return ReplayOutcome.Diverged(i + 1, assertion.description, "", error = verdict)
                    }
                }
                allowedPopups = (allowedPopups + popupRules).distinct()
                return null
            }
            val verb = tools.index[step.tool]?.takeIf { it.routable }?.verb ?: return diverged("not a replayable action", "")
            // 锁屏、被拿走时先等;等完再读屏,核对和执行都按等完之后的一屏(执行入口不再等第二次)
            gate()
            val opensWithoutInitialPage = choice.explicitSteps && verb == Verb.LaunchApp &&
                step.before.packageName == null && step.before.texts.isEmpty()
            val snap = if (opensWithoutInitialPage) null else read() ?: return diverged("the screen could not be read", "")
            if (snap?.protected == true) return diverged("the page is protected", PROTECTED_SEEN)
            val seen = snap?.let(::summary).orEmpty()
            step.before.packageName?.let { if (snap?.packageName != it) return diverged("the foreground app is not $it", seen) }
            beforePopups = snap?.let(TestPopupEvidence::read).orEmpty()
            val names = snap?.elements.orEmpty().map { it.name.trim() }.toSet()
            val need = minOf(2, step.before.texts.size)
            if (step.before.texts.count { it in names } < need) return diverged("the page before the action does not match", seen)

            val args = build(step, choice.slots) ?: return diverged("the slots in the arguments cannot be filled", seen)
            val target = step.target?.let { selector -> snap?.let { find(it, selector, choice.slots, choice.explicitSteps) } }
            if (choice.explicitSteps && verb == Verb.Tap) {
                val pkg = requireNotNull(step.after.packageName)
                for (popup in beforePopups) {
                    val known = allowedPopups.any { popup.matches(it, pkg) }
                    val blocked = target?.let(popup::blocks) ?: popup.modal
                    if (blocked || (!known && observedPopups.none { it.samePopup(popup) })) {
                        val detail = popup.description()
                        val assessment = TestAssertionSpec(
                            "unexpected-popup", TestAssertionKind.HARD,
                            if (known) "允许的弹窗仍遮挡目标" else "未知弹窗", required = blocked,
                        )
                        publishCheckpoint(i, assessment, if (blocked) "cannot_verify" else "observed",
                            detail, clock(), if (blocked) checkpointScreenshot(pkg) else null)
                        if (blocked) return diverged("弹窗挡住后续操作", detail, error = "cannot_verify")
                        observedPopups += popup
                    }
                }
            }
            if (step.target != null && target == null) return diverged("the target element is not unique or not found", seen)
            if (verb == Verb.Tap && target == null) return diverged("the tap has no target to check", seen)
            // 链接只开参考资料里此刻还在的:资料改过,路线里记着的链接就不再放行
            if (verb == Verb.OpenLink) {
                fun arg(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
                if (!tools.linkAllowed(arg("action"), arg("uri"), arg("package"))) return diverged("the link is no longer in the reference material", seen)
            }
            val call = target?.let { JsonObject(args + mapOf("ref" to JsonPrimitive(it.ref), "snapshotId" to JsonPrimitive(requireNotNull(snap).snapshotId))) } ?: args

            val id = "replay-${++seq}"
            val outcome = try {
                val origin = if (executor.testReviewer != null) Origin.TestReplay(i + 1) else Origin.Replay
                executor.run(Part.ToolCall(id, step.tool, call.toString()), origin)
            } catch (e: AppAccessDenied) {
                if (e.code != AppAccessDenied.TEST_ACTION_UNVERIFIED || checkpoints.isEmpty()) throw e
                event(i, true, describe(step, choice.slots))
                if ((e.cause as? AppAccessDenied)?.code != AppAccessDenied.TEST_TARGET_TIMEOUT) {
                    publishCheckpoint(i + 1, checkpoints.first(), "cannot_verify", "操作后未能确认目标窗口", clock())
                    throw e
                }
                // The click was already dispatched. Only the checkpoint's read may be retried.
                checkPage()?.let { return it }
                continue
            }
            val out = when (val o = outcome) {
                is ActionOutcome.Ran -> o
                is ActionOutcome.Refused -> when (o.code) {
                    "guard_stopped", "guard_warning" -> return diverged("the action guard raised a warning", seen)
                    "confirmation_required", "confirmation_mismatch" -> {
                        event(i, false, "irreversible action, handed back to the model for confirmation")
                        return ReplayOutcome.StoppedForConfirmation(i)
                    }
                    "target_unresolved" -> return diverged("cannot tell which element the tap would hit", seen)
                    "own_app" -> return diverged("it acts on Mika itself", seen)
                    // #217:非 Ui/无人值守来源回放到付款步,审批策略自动拒绝——这轮永远等
                    // 不来同意,不是「等确认」,交还模型向用户说明后按未完成收尾。
                    "approval_unavailable" -> return diverged(
                        "this run cannot get approval for a payment step", seen,
                        error = "approval_unavailable",
                    )
                    else -> if (com.wangzan101.mika.core.access.AppAccessDenied.isAppAccessCode(o.code)) {
                        return diverged("the current page is outside the test scope or cannot be verified", seen, error = o.code)
                    } else error("unexpected refusal ${o.code}")
                }
                is ActionOutcome.Cancelled -> return diverged("cancelled", seen)
            }
            val exec = out.exec
            if (exec.outcome != null || exec.content["ok"] != JsonPrimitive(true)) {
                val error = (exec.content["error"] as? JsonPrimitive)?.contentOrNull
                return diverged("the action failed" + error?.let { ": $it" }.orEmpty(), seen, executed = exec.outcome != null || error !in NOT_EXECUTED, error = error)
            }
            if (choice.explicitSteps && checkpoints.isNotEmpty() && step.after.texts.isEmpty()) {
                // The following read-only step owns the expected-page check and its timeout.
                event(i, true, describe(step, choice.slots))
                checkPage()?.let { return it }
                continue
            }
            // Legacy routes still compare their original post-action anchors.
            val fresh = out.seen ?: tools.interfaces.peek()
            val effective = effectiveWrite(verb, exec.content)
            val now = fresh?.let { if (it.protected) PROTECTED_SEEN else summary(it) } ?: seen
            val shown = fresh?.elements?.map { it.name.trim() }?.toSet().orEmpty()
            val landed = exec.content["changed"] == JsonPrimitive(true) || exec.content["verification"] == JsonPrimitive("match") ||
                (effective && verb in OPENS) ||
                step.after.texts.any { it in shown }
            if (choice.explicitSteps && (fresh?.protected == true ||
                    (step.after.packageName != null && fresh?.packageName != step.after.packageName) ||
                    !shown.containsAll(step.after.texts))) {
                return diverged("the expected page after the action was not observed", now, executed = true)
            }
            if (!landed && (!choice.explicitSteps || step.after.texts.isNotEmpty())) {
                return diverged("no expected change after the action", now, executed = true)
            }
            event(i, true, describe(step, choice.slots))
            checkPage()?.let { return it }
        }
        return ReplayOutcome.Completed(total)
    }

    private suspend fun verifyCheckpoint(step: Int, assertion: TestAssertionSpec, target: String): String {
        val started = clock()
        var verdict = "cannot_verify"
        var reason = "无法读取已确认归属的目标窗口"
        try {
            withTimeoutOrNull(15_000L) {
                while (true) {
                    val screen = tools.interfaces.peek()
                    if (screen?.packageName == target && screen.hasWindow && !screen.protected && screen.captureError == null) {
                        val texts = screen.elements.filter { !it.editable && !it.secret }.map { it.name }
                        if (texts.any(String::isNotBlank)) {
                            if (TestLiteralEvidence.contains(requireNotNull(assertion.expectedText), texts)) {
                                verdict = "pass"
                                reason = "目标页面已出现预期文字"
                                break
                            }
                            verdict = "fail"
                            reason = "目标页面在等待时间内未出现预期文字"
                        }
                    } else {
                        verdict = "cannot_verify"
                        reason = "无法读取已确认归属的目标窗口"
                    }
                    delay(250L)
                }
            }
        } catch (e: AppAccessDenied) {
            publishCheckpoint(step, assertion, "cannot_verify", "无法确认目标窗口归属", started)
            if (e.code == AppAccessDenied.TEST_TARGET_ON_MAIN) throw e
            return "cannot_verify"
        }
        val duration = (clock() - started).coerceAtLeast(0)
        val shot = if (verdict == "fail" || executor.testReviewer != null) checkpointScreenshot(target) else null
        publishCheckpoint(step, assertion, verdict, reason, started, shot, duration)
        return verdict
    }

    private class PopupCheck(val assertion: TestAssertionSpec) {
        val mode = requireNotNull(assertion.popup)
        var result: Pair<String, String>? = null
        var readable = false
        var uncertain = false
        var lastPopup: TestPopupEvidence? = null
    }

    private suspend fun verifyPopupCheckpoints(
        step: Int, assertions: List<TestAssertionSpec>, target: String, before: List<TestPopupEvidence>,
    ): Map<String, String> {
        if (assertions.isEmpty()) return emptyMap()
        val started = clock()
        val checks = assertions.map(::PopupCheck)
        try {
            withTimeoutOrNull(15_000L) {
                while (checks.any { it.result == null }) {
                    val screen = tools.interfaces.peek()
                    val readable = screen?.packageName == target && screen.hasWindow && !screen.protected &&
                        screen.captureError == null && (screen.web != null || screen.windows.any { it.nodes.isNotEmpty() })
                    val popups = if (readable) TestPopupEvidence.read(requireNotNull(screen)) else emptyList()
                    for (check in checks.filter { it.result == null }) {
                        check.readable = readable
                        if (!readable) continue
                        val candidates = if (check.mode == TestPopupExpectation.Required) {
                            popups.filter { popup -> before.none { it.samePopup(popup) } }
                        } else popups
                        check.lastPopup = candidates.firstOrNull()
                        val match = candidates.firstOrNull { it.matches(check.assertion, target) }
                        if (match != null) {
                            val forbidden = check.mode == TestPopupExpectation.Forbidden
                            val reason = if (forbidden) "出现禁止的弹窗" else "匹配到预期弹窗"
                            check.result = (if (forbidden) "fail" else "pass") to "$reason · ${match.description()}"
                        } else {
                            check.uncertain = check.uncertain || candidates.any { !it.readable }
                            if (check.mode == TestPopupExpectation.Allowed && !check.uncertain) {
                                check.result = "pass" to "当前未出现匹配的可选弹窗"
                            }
                        }
                    }
                    // Keep the forbidden popup and its screenshot together, even if it closes by itself.
                    if (checks.any { it.assertion.required && it.result?.first == "fail" }) break
                    if (checks.any { it.result == null }) delay(250L)
                }
            }
        } catch (e: AppAccessDenied) {
            if (e.code == AppAccessDenied.TEST_TARGET_ON_MAIN) throw e
            for (check in checks.filter { it.result == null }) check.readable = false
        }
        val stoppedEarly = checks.any { it.assertion.required && it.result?.first == "fail" }
        val duration = (clock() - started).coerceAtLeast(0)
        val results = checks.map { check ->
            val observed = check.lastPopup?.let { " · " + it.description() }.orEmpty()
            val (verdict, reason) = check.result ?: when {
                stoppedEarly -> "cannot_verify" to "本步骤已匹配禁止的弹窗"
                !check.readable -> "cannot_verify" to "无法读取已确认归属的目标窗口，无法核查弹窗"
                check.uncertain -> "cannot_verify" to "检测到弹窗，但窗口归属或内容不可读$observed"
                check.mode == TestPopupExpectation.Required -> "fail" to "等待时间内未出现匹配的弹窗$observed"
                else -> "pass" to "等待时间内未出现匹配的弹窗"
            }
            Triple(check.assertion, verdict, reason)
        }
        val shot = if (executor.testReviewer != null || results.any { it.second != "pass" }) checkpointScreenshot(target) else null
        return results.associate { (assertion, verdict, reason) ->
            publishCheckpoint(step, assertion, verdict, reason, started,
                shot.takeUnless { verdict == "pass" && executor.testReviewer == null }, duration)
            assertion.id to verdict
        }
    }

    private fun TestPopupEvidence.description(): String =
        listOfNotNull(owner, text.take(3).joinToString(" / ").take(200).ifBlank { null })
            .joinToString(" · ").ifBlank { "弹窗内容不可读" }.let(Redactor::text)

    private suspend fun checkpointScreenshot(target: String): Int? = withTimeoutOrNull(1_000L) {
        try {
            val evidence = tools.evidence(withImage = true)
            evidence.freshImage.takeIf { !evidence.protected && evidence.fresh.any { it.place?.name == target } }
                ?.let { if (executor.testReviewer != null) executor.recorder.saveEvidenceFrame(it) else executor.recorder.saveFrame(it) }
        } catch (_: AppAccessDenied) {
            null
        }
    }

    private fun publishCheckpoint(step: Int, assertion: TestAssertionSpec, verdict: String, reason: String,
        started: Long, shot: Int? = null, duration: Long = (clock() - started).coerceAtLeast(0)) {
        emit(RunEvent.AssertionStep(clock(), step, assertion.id, Redactor.text(assertion.description),
            verdict, reason, duration, shot, assertion.required,
            "未取得可确认归属的核查时截图".takeIf { shot == null && executor.testReviewer != null }))
    }

    private suspend fun read(): ScreenSnapshot? = try {
        // 读路线此刻所在的那块屏(最近一步动作的那块)
        val dump = tools.index.nameOf(Verb.ListElements, tools.surface)!!
        val r = tools.executeRead(Part.ToolCall("replay-read-${++seq}", dump, "{}"), 0)
        (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let { tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it)))) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is com.wangzan101.mika.core.access.AppAccessDenied &&
            e.code == com.wangzan101.mika.core.access.AppAccessDenied.TEST_TARGET_ON_MAIN) throw e
        null
    }

    /** 去掉编号;每个字符串参数里的 `{n}` 都换成槽值。槽号超出范围、或非字符串参数里带着槽,为 null。 */
    private fun build(step: RouteStep, slots: List<String>): JsonObject? {
        val o = try { Json.parseToJsonElement(step.argsJson) as? JsonObject } catch (e: Exception) { null } ?: return null
        val out = mutableMapOf<String, JsonElement>()
        for ((k, v) in o) {
            if (k == "ref" || k == "snapshotId" || k == "target") continue
            out[k] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(fill(v.content, slots) ?: return null)
                SLOT.containsMatchIn(v.toString()) -> return null
                else -> v
            }
        }
        return JsonObject(out)
    }

    /**
     * 在当前屏里按选择器找唯一的目标。名字为空不比名字;`{n}` 先换成槽值。
     * 记录时唯一、现在却不止一个:页面已不是那时的样子(如列表里多了同名条目),不认。
     * 记录时就不唯一:取同序号的那个,且只有它离记录时的位置不超过屏宽 15% 才认。
     */
    private fun find(s: ScreenSnapshot, sel: Selector, slots: List<String>, explicitSteps: Boolean): UiElement? {
        val name = fill(sel.name, slots) ?: return null
        val same = s.elements.filter {
            (it.role == sel.role || (explicitSteps && sel.role.isEmpty() && !sel.resourceId.isNullOrBlank())) &&
                it.resourceId == sel.resourceId && (name.isEmpty() || it.name.trim() == name)
        }
        if (same.size == 1) return same.single()
        if (same.isEmpty() || sel.uniqueAtRecord || sel.bounds.size != 4) return null
        fun near(e: UiElement) = e.bounds.size == 4 && hypot(cx(e.bounds) - cx(sel.bounds), cy(e.bounds) - cy(sel.bounds)) <= NEAR
        val pick = same.getOrNull(sel.ordinal)?.takeIf(::near) ?: return null
        return pick.takeIf { same.count(::near) == 1 }
    }

    private fun cx(b: List<Int>) = (b[0] + b[2]) / 2.0
    private fun cy(b: List<Int>) = (b[1] + b[3]) / 2.0

    private fun summary(s: ScreenSnapshot): String =
        "${s.packageName ?: "unknown app"}: " + s.elements.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct().take(8).joinToString(", ")

    private fun emit(e: RunEvent) {
        try { sink.event(e) } catch (x: CancellationException) { throw x } catch (x: Exception) { /* 记录失败不影响回放 */ }
    }

    companion object {
        /** 这些错误在动作执行之前就拒了,界面没被动过。 */
        private val NOT_EXECUTED = setOf(
            "invalid_arguments", "unknown_tool", "invalid_link", "link_unresolved", "ref_expired", "app_in_use_by_other_task",
            "app_wait_would_deadlock", "app_wait_timed_out",
            "app_in_use_by_user", "app_not_found", "no_app_open", "confirmation_required", "batch_stopped",
        )

        /** 屏宽 15%(0–999 坐标)。 */
        private const val NEAR = 150.0
        private const val PROTECTED_SEEN = "a protected page"
        private val SLOT = Regex("\\{(\\d+)\\}")

        /** 把 `{n}` 换成第 n 个槽值;槽号不存在为 null。 */
        internal fun fill(s: String, slots: List<String>): String? {
            var bad = false
            val out = SLOT.replace(s) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { bad = true; "" } }
            return out.takeUnless { bad }
        }

        /** 给模型看的一步说明。 */
        fun describe(step: RouteStep, slots: List<String>): String {
            val o = try { Json.parseToJsonElement(step.argsJson) as? JsonObject } catch (e: Exception) { null }
            val what = listOfNotNull(
                step.target?.name?.let { fill(it, slots) }?.takeIf { it.isNotEmpty() }?.let { "「$it」" },
                (o?.get("text") as? JsonPrimitive)?.contentOrNull?.let { fill(it, slots) }?.let { "type 「$it」" },
                (o?.get("package") as? JsonPrimitive)?.contentOrNull,
                (o?.get("direction") as? JsonPrimitive)?.contentOrNull,
                (o?.get("key") as? JsonPrimitive)?.contentOrNull,
            ).joinToString(" ")
            return if (what.isEmpty()) step.tool else "${step.tool} $what"
        }
    }
}
