package com.wangzan101.mika.testworkspace

import com.wangzan101.mika.core.access.AppAccessDenied
import com.wangzan101.mika.core.record.ExplorationIssueKind
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal object TestReportCopy {
    fun stepReview(review: RunEvent.TestStepReview): String = listOfNotNull(
        when (review.execution) {
            "failed" -> "操作出错"
            "unverified" -> "操作后窗口待核实"
            "unchanged" -> "已执行，界面未变化"
            else -> "已获取操作结果"
        },
        when (review.visual) {
            "clear" -> "画面未发现明显异常"
            "issue" -> "画面异常"
            "review" -> "画面需复核"
            else -> "视觉检查未完成"
        },
        review.detail,
        review.screenshotNote,
    ).joinToString(" · ")

    fun issueTitle(kind: ExplorationIssueKind): String = when (kind) {
        ExplorationIssueKind.Error -> "探索错误"
        ExplorationIssueKind.CannotVerify -> "无法验证"
        ExplorationIssueKind.Mismatch -> "与预期不符"
        ExplorationIssueKind.UnexpectedPopup -> "弹窗待核实"
        ExplorationIssueKind.PopupBlocked -> "弹窗阻塞"
        ExplorationIssueKind.Visual -> "画面需复核"
        ExplorationIssueKind.VisualError -> "画面异常"
    }

    fun issueDetail(issue: RunEvent.ExplorationIssue): String = listOfNotNull(
        issue.expected?.let { "预期 $it" },
        issue.actual,
        if (issue.blocked) "探索已停止" else null,
        issue.captureNote,
        issue.beforeScreenshotId?.let { "附异常前截图" },
    ).joinToString(" · ")

    private val han = Regex("\\p{IsHan}")
    private val latinWord = Regex("[A-Za-z]{2,}")

    fun isChinese(text: String): Boolean =
        han.findAll(text).count() > latinWord.findAll(text).count()

    fun result(run: RunSummary): String = if (run.endedAtMs == null) "运行中" else status(testRunResult(run))

    fun status(value: String): String = when (value) {
        "pass", "met" -> "通过"
        "observed" -> "已观察"
        "fail", "unmet" -> "失败"
        "blocked" -> "运行受阻"
        "failed" -> "没有完成"
        "error" -> "运行出错"
        "cancelled", "canceled" -> "已取消"
        "done", "succeeded" -> "执行完成"
        "no_assertions" -> "执行完成，未验收"
        "cannot_verify", "unverified", "unknown" -> "无法判定"
        "partial" -> "部分完成"
        else -> "待核实"
    }

    fun action(name: String): String = when (name) {
        "phone_launch_app" -> "打开应用"
        "phone_tap" -> "点击"
        "phone_type_text" -> "输入文字"
        "phone_clear_text" -> "清空文字"
        "phone_back" -> "返回"
        "phone_scroll" -> "滚动"
        "phone_swipe" -> "滑动"
        "phone_gesture" -> "拖动或手势"
        "phone_double_tap" -> "双击"
        "phone_observe", "phone_list_elements" -> "读取界面"
        "phone_screenshot" -> "截图"
        "wait", "phone_wait" -> "等待"
        else -> name.takeIf { it.any { ch -> ch in '\u4e00'..'\u9fff' } } ?: "执行操作"
    }

    fun failure(code: String?): String? = when (code) {
        "app_not_in_front" -> "目标应用未出现在测试虚拟屏"
        "app_in_use_by_user" -> "目标应用正在主屏使用"
        "app_in_use_by_other_task" -> "目标应用正被其他任务使用"
        "app_not_found" -> "找不到目标应用"
        "launch_failed" -> "打开应用失败"
        AppAccessDenied.TEST_TARGET_TIMEOUT -> "两轮等待后仍无法确认目标应用"
        AppAccessDenied.TEST_TAP_UNVERIFIED -> "点击已发送，后续结果未核实"
        AppAccessDenied.TEST_ACTION_UNVERIFIED -> "操作后未能核实目标窗口"
        AppAccessDenied.TEST_TARGET_ON_MAIN -> "被测应用已移到主屏"
        "login_already_submitted" -> "本次测试已发送登录，请核查结果"
        "login_single_tap_required" -> "登录按钮只接受单击"
        "app_access_test_scope" -> "当前窗口不在测试应用范围内或归属未确认"
        "app_access_unverified" -> "无法确认当前应用"
        "app_access_unavailable" -> "暂时无法核对应用访问权限"
        "app_access_protected", "protected" -> "此界面需要用户操作"
        "app_blocked" -> "应用访问已禁用"
        "ref_expired" -> "界面已变化，原控件定位已失效"
        "no_app_open" -> "尚未打开应用"
        else -> null
    }

    private fun fields(json: String): JsonObject? =
        runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()

    fun legacyActionCheck(event: RunEvent.ToolResult): RunEvent.ActionVerification? {
        val result = fields(event.resultJson) ?: return null
        fun field(key: String) = result[key] as? JsonPrimitive
        if (field("error")?.contentOrNull != AppAccessDenied.TEST_TAP_UNVERIFIED ||
            field("executed")?.booleanOrNull != true) return null
        return RunEvent.ActionVerification(event.atMs, event.step, event.callId ?: event.tool, null,
            field("verificationError")?.contentOrNull ?: AppAccessDenied.TEST_TAP_UNVERIFIED, event.screenshotId)
    }

    fun windowCheck(event: RunEvent.ActionVerification): String =
        if (event.error == null) "目标窗口已核实"
        else "目标窗口待核实 · ${failure(event.error) ?: "核查未完成"}"

    fun failed(event: RunEvent.ToolResult): Boolean =
        legacyActionCheck(event) == null && (fields(event.resultJson)?.get("ok") as? JsonPrimitive)?.booleanOrNull == false

    fun toolDetail(event: RunEvent.ToolResult): String {
        val fields = fields(event.resultJson)
        val ok = (fields?.get("ok") as? JsonPrimitive)?.booleanOrNull
        val error = (fields?.get("error") as? JsonPrimitive)?.content
        val result = when {
            legacyActionCheck(event) != null || fields?.get("executed") == JsonPrimitive(true) -> "已发送"
            ok == true -> if (event.changed == false) "已执行，界面未变化" else "已执行"
            ok == false -> failure(error) ?: "操作未完成"
            else -> "结果未记录"
        }
        val retry = " · 已在按钮中心补点一次".takeIf { fields?.get("centerRetried") == JsonPrimitive(true) }.orEmpty()
        return "第 ${event.step} 步 · ${action(event.tool)} · $result$retry"
    }

    fun replayDetail(event: RunEvent.Replay): String {
        val result = if (event.matched) "已匹配" else failure(event.detail) ?: "回放未匹配"
        return "第 ${event.step}/${event.total} 步 · $result"
    }
}
