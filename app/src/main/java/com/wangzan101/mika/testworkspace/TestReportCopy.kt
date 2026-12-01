package com.wangzan101.mika.testworkspace

import com.wangzan101.mika.core.access.AppAccessDenied
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal object TestReportCopy {
    private val han = Regex("\\p{IsHan}")
    private val latinWord = Regex("[A-Za-z]{2,}")

    fun isChinese(text: String): Boolean =
        han.findAll(text).count() > latinWord.findAll(text).count()

    fun result(run: RunSummary): String = if (run.endedAtMs == null) "运行中" else status(testRunResult(run))

    fun status(value: String): String = when (value) {
        "pass", "met" -> "通过"
        "fail", "unmet" -> "失败"
        "blocked" -> "运行受阻"
        "failed" -> "没有完成"
        "error" -> "运行出错"
        "cancelled", "canceled" -> "已取消"
        "done", "succeeded" -> "执行完成"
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
        "phone_scroll", "phone_swipe" -> "滑动"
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

    fun failed(event: RunEvent.ToolResult): Boolean =
        (fields(event.resultJson)?.get("ok") as? JsonPrimitive)?.booleanOrNull == false

    fun toolDetail(event: RunEvent.ToolResult): String {
        val fields = fields(event.resultJson)
        val ok = (fields?.get("ok") as? JsonPrimitive)?.booleanOrNull
        val error = (fields?.get("error") as? JsonPrimitive)?.content
        val result = when (ok) {
            true -> if (event.changed == false) "已执行，界面未变化" else "已执行"
            false -> failure(error) ?: "操作未完成"
            null -> "结果未记录"
        }
        val evidence = if (error == AppAccessDenied.TEST_TAP_UNVERIFIED && event.screenshotId != null) "（附点击前截图）" else ""
        return "第 ${event.step} 步 · ${action(event.tool)} · $result$evidence"
    }

    fun replayDetail(event: RunEvent.Replay): String {
        val result = if (event.matched) "已匹配" else failure(event.detail) ?: "回放未匹配"
        return "第 ${event.step}/${event.total} 步 · $result"
    }
}
