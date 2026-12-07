package com.wangzan101.mika.core.access

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 应用分类仅用于整理列表,不决定执行权限。名字按界面语言放在 app 侧资源里(values/strings_appaccess.xml)。 */
enum class AppCategory {
    Finance, Social, Game, Shopping, Productivity, Media, Other, Unknown;
}

data class AppClassification(val category: AppCategory, val reason: String = "", val manual: Boolean = false)

data class AppAccessState(
    val blocked: Set<String> = emptySet(),
    val shareAllowed: Set<String> = emptySet(),
    val classifications: Map<String, AppClassification> = emptyMap(),
    val available: Boolean = true,
    val revision: Long = 0,
) {
    fun denial(packageName: String?): AppAccessDenied? = when {
        !available -> AppAccessDenied("app_access_unavailable", null)
        packageName.isNullOrBlank() && blocked.isNotEmpty() -> AppAccessDenied("app_access_unverified", null)
        packageName in blocked -> AppAccessDenied("app_blocked", packageName)
        else -> null
    }

    fun canShare(packageName: String): Boolean = available && (packageName !in blocked || packageName in shareAllowed)
}

/** 每次读取最新状态,不在任务开始时冻结权限。 */
fun interface AppAccessPolicy {
    fun current(): AppAccessState

    companion object {
        val ALLOW = AppAccessPolicy { AppAccessState() }
    }
}

class AppAccessDenied(val code: String, val packageName: String?) : RuntimeException(
    when (code) {
        "app_blocked" ->
            "Application $packageName is disabled by the user in Application access. Do not retry it, read it again, or try to bypass this with shell or another app. " +
                "Reconsider the plan: if another app, screen, share target or web route can still achieve the user's goal, continue there. " +
                "If this app is required, stop and tell the user plainly that this app is disabled in Settings > Application access and can be allowed there; do not repeat this error or show its code."
        "app_access_test_scope" -> "操作超出指定测试 App，或当前页面无法归属到指定 App。"
        TEST_TARGET_ON_MAIN -> "被测应用已移到主屏，定时回归受阻。"
        TEST_TARGET_TIMEOUT -> "等待目标测试 App 超时，已重新核查一次。"
        TEST_TAP_UNVERIFIED -> "点击已发送，后续结果未核实。请查看目标应用当前页面。"
        TEST_ACTION_UNVERIFIED -> "操作已发送，后续目标窗口未能核实。"
        "app_access_protected" ->
            "This is an authorization or screen-sharing interface that only the user may operate. Stop and ask the user to handle this step. Do not tap or type here."
        "app_access_unavailable" ->
            "Application access settings are unavailable, so permission cannot be checked. Do not use phone tools. Tell the user to repair or reset Application access in Settings."
        else ->
            "Cannot verify which application is in front. This operation was not performed and no permission was changed. Observe the screen again to identify the app; if it stays uncertain, stop and ask the user."
    },
) {
    companion object {
        const val TEST_TARGET_ON_MAIN = "app_access_test_target_on_main"
        const val TEST_TARGET_TIMEOUT = "app_access_test_target_timeout"
        const val TEST_TAP_UNVERIFIED = "app_access_test_tap_unverified"
        const val TEST_ACTION_UNVERIFIED = "app_access_test_action_unverified"

        /** 应用访问拒绝不是普通操作失败:要交给模型,不能当成任务异常。 */
        fun isAppAccessCode(code: String): Boolean = code == "app_blocked" || code.startsWith("app_access_")
    }
}

/** Local to one operation. Android can acknowledge input before a later window check fails. */
internal class TestActionReceipt(private val onSent: () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TestActionReceipt>

    var sent = false
        private set
    var beforeFrame: ByteArray? = null

    fun markSent() {
        if (sent) return
        sent = true
        onSent()
    }
}

/** Record an acknowledged Android operation before readback or window checks. */
suspend fun recordTestActionDispatch() {
    currentCoroutineContext()[TestActionReceipt]?.markSent()
}
