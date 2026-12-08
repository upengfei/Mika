package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.UiElement
import com.wangzan101.mika.core.uistate.UiStates
import com.wangzan101.mika.core.uistate.UiTreeNode
import com.wangzan101.mika.core.uistate.Verification
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A single in-app lookup, with one recorded tool call per exploration step. */
internal class ExplorationAppSearch(private val packageName: String, val query: String) {
    enum class Stage { Entry, Locate, Focus, Input, Result, Opened, Finished }
    data class Failure(val message: String, val canContinue: Boolean)

    private var stage = Stage.Entry
    private var locateAttempts = 0
    private var retryTop = 0
    private var startedOnSearchPage = false
    private var preTapFocus: UiElement? = null
    private var visualRef: Pair<String, String>? = null
    private var openingScreen: List<UiElement> = emptyList()
    private var openingWindowId: Int? = null
    private var queryVerified = false
    private var opened = false

    val active: Boolean get() = stage in Stage.Locate..Stage.Opened
    val requiresRegisteredScreen: Boolean get() = stage in setOf(Stage.Locate, Stage.Input, Stage.Result)
    val tappingLocatedEntry: Boolean get() = stage == Stage.Focus && visualRef != null
    private var failure: Failure? = null

    fun takeFailure(): Failure? = failure.also { failure = null }

    fun arm(screen: ScreenSnapshot?): Boolean {
        if (stage != Stage.Entry || !valid(screen)) return false
        val entries = entries(requireNotNull(screen))
        val onAppList = onAppList(screen)
        if (entries.none { it.target != null } && !onAppList) return false
        stage = Stage.Locate
        return true
    }

    fun cancel() { stage = Stage.Finished }

    fun onUnresolvedTarget(): Boolean {
        if (stage != Stage.Focus) return false
        entryFailed("搜索框的定位已失效。")
        return true
    }

    fun waitingForScreen(screen: ScreenSnapshot?): Boolean {
        if (!valid(screen)) return false
        val current = requireNotNull(screen)
        return when (stage) {
            Stage.Input -> searchInput(current) == null
            Stage.Result -> !searchApplied(current) || results(current).isEmpty()
            Stage.Opened -> !leftResults(current)
            else -> false
        }
    }

    fun next(step: Int, screen: ScreenSnapshot?, toolName: (Verb) -> String?): Part.ToolCall? {
        if (!active) return null
        if (!valid(screen)) return failed("无法核实应用内搜索所在的目标窗口。")
        requireNotNull(screen)
        return when (stage) {
            Stage.Locate -> {
                val targets = entries(screen)
                val entry = targets.singleOrNull()?.target
                startedOnSearchPage = isSearchPage(screen)
                preTapFocus = screen.elements.singleOrNull { it.usable() && it.editable && it.focused }
                when {
                    targets.size > 1 -> entryFailed("发现多个同名应用搜索框。")
                    entry != null -> toolName(Verb.Tap)?.let {
                        call(step, it, entry.ref, screen.snapshotId).also { stage = Stage.Focus }
                    } ?: entryFailed("当前无法点击应用搜索入口。")
                    onAppList(screen) -> toolName(Verb.FindVisually)?.let { locate(step, screen, it) }
                        ?: entryFailed("当前无法使用截图定位搜索框。")
                    else -> entryFailed("当前页面没有可核实的应用搜索框。")
                }
            }
            Stage.Focus -> {
                val (ref, snapshotId) = visualRef ?: return entryFailed("无法定位应用搜索框。")
                if (!onAppList(screen)) return entryFailed("搜索框所在的应用列表已经离开。")
                val tap = toolName(Verb.Tap) ?: return entryFailed("当前无法点击应用搜索入口。")
                call(step, tap, ref, snapshotId)
            }
            Stage.Input -> {
                val field = searchInput(screen) ?: return entryFailed("点击后无法确认搜索框焦点或搜索页。")
                val input = toolName(Verb.TypeText) ?: return entryFailed("当前无法向应用搜索框输入。")
                call(step, input, field.ref, screen.snapshotId, query)
            }
            Stage.Result -> {
                if (!searchApplied(screen)) return failed("无法确认应用搜索框中已输入「$query」。")
                val matches = results(screen)
                when (matches.size) {
                    0 -> failed("搜索「$query」后，未找到可打开的同名应用。")
                    1 -> {
                        val result = matches.single()
                        if (!result.clickable) return failed("找到了同名应用「$query」，但无法核实可点击的入口。")
                        openingScreen = screen.elements
                        openingWindowId = ExplorationWebView.focusedWindow(screen)
                        val tap = toolName(Verb.Tap) ?: return failed("当前无法打开应用搜索结果。")
                        call(step, tap, result.ref, screen.snapshotId)
                    }
                    else -> failed("搜索「$query」后，发现多个同名应用，无法确认要打开哪一个。")
                }
            }
            Stage.Opened -> {
                if (!leftResults(screen)) return failed("点击「$query」后，未能核实应用已打开。")
                opened = true
                stage = Stage.Finished
                null
            }
            else -> null
        }
    }

    fun after(result: JsonObject) {
        if (stage == Stage.Locate) {
            val ref = (result["ref"] as? JsonPrimitive)?.contentOrNull
            val id = (result["snapshotId"] as? JsonPrimitive)?.contentOrNull
            val y = (result["y"] as? JsonPrimitive)?.intOrNull
            val inSearchRegion = locateAttempts == 1 || (y != null && y in retryTop..SEARCH_REGION_BOTTOM)
            val confirmedByLabel = locateAttempts == 2 &&
                (result["seen"] as? JsonPrimitive)?.contentOrNull?.trim() == "搜索应用"
            if (result["ok"] == JsonPrimitive(true) && result["found"] == JsonPrimitive(true) &&
                !ref.isNullOrBlank() && !id.isNullOrBlank() &&
                (result["unverified"] != JsonPrimitive(true) || confirmedByLabel) && inSearchRegion
            ) {
                visualRef = ref to id
                stage = Stage.Focus
            } else if (locateAttempts == 2) {
                entryFailed("标题下方的搜索框位置未通过复核。")
            }
            return
        }
        if (result["ok"] == JsonPrimitive(false)) {
            if (stage == Stage.Focus) {
                entryFailed("点击应用搜索框失败。")
                return
            }
            failed(when (stage) {
                Stage.Input -> "未能向应用搜索框输入「$query」。"
                Stage.Result -> "点击搜索结果「$query」失败。"
                else -> "无法定位应用搜索框。"
            })
            return
        }
        stage = when (stage) {
            Stage.Focus -> Stage.Input
            Stage.Input -> {
                queryVerified = result["verification"] == JsonPrimitive(Verification.MATCH.wire)
                Stage.Result
            }
            Stage.Result -> Stage.Opened
            else -> stage
        }
    }

    fun openedNotice(): String? {
        if (!opened) return null
        opened = false
        return "已在搜索结果中找到并打开「$query」。请从当前页面继续原测试。"
    }

    private fun valid(screen: ScreenSnapshot?): Boolean =
        screen != null && screen.packageName == packageName && screen.hasWindow &&
            !screen.protected && screen.captureError == null && !screen.changedDuringRead

    private fun onAppList(screen: ScreenSnapshot): Boolean =
        screen.elements.any { it.usable() && it.name.trim() in APP_LIST_LABELS }

    private fun locate(step: Int, screen: ScreenSnapshot, tool: String): Part.ToolCall {
        locateAttempts++
        val title = screen.elements.first { it.usable() && it.name.trim() in APP_LIST_LABELS }
        val target = if (locateAttempts == 1) {
            "应用列表顶部、用于按应用名称筛选的「搜索应用」输入框。只有明确看到这个搜索入口才定位。"
        } else {
            retryTop = (title.bounds.getOrNull(3) ?: SEARCH_REGION_BOTTOM).coerceAtLeast(0)
            "只找页面顶部标题「${title.name.trim()}」正下方、带放大镜和「搜索应用」提示字的横向搜索入口。框出完整入口，排除标题栏按钮和应用列表。"
        }
        return Part.ToolCall("app-search-$step", tool, buildJsonObject {
            put("target", target)
            put("text", "搜索应用")
        }.toString())
    }

    private fun leftResults(screen: ScreenSnapshot): Boolean {
        if (screen.elements.isEmpty() || screen.elements == openingScreen ||
            screen.elements.any { it.editable && it.name.trim() == query } || entries(screen).isNotEmpty()
        ) return false

        val sameName = results(screen)
        if (sameName.isEmpty()) return true
        // A static title in the destination window can have the same name as the result that was tapped.
        val window = ExplorationWebView.focusedWindow(screen)
        return openingWindowId != null && window != null && window != openingWindowId && sameName.none { it.clickable }
    }

    private fun searchApplied(screen: ScreenSnapshot): Boolean =
        queryVerified || screen.elements.any { it.usable() && it.editable && !it.hint && it.name.trim() == query }

    private data class SearchEntry(val ref: String?, val bounds: List<Int>, val target: UiElement?)

    private fun entries(screen: ScreenSnapshot): List<SearchEntry> {
        val visible = screen.elements.filter { it.usable() }.associateBy { it.ref }
        val labels = visible.values.filter { it.searchLabels().any(APP_SEARCH_LABELS::contains) }.associateBy { it.ref }
        val treeLabels = mutableSetOf<String>()
        val entries = mutableListOf<SearchEntry>()
        fun addEntry(ref: String?, bounds: List<Int>, target: UiElement?) {
            entries += if (target != null) SearchEntry(target.ref, target.bounds, target) else SearchEntry(ref, bounds, null)
        }
        fun visit(node: UiTreeNode, parent: UiElement?) {
            if (!node.enabled || node.secret) return
            val direct = visible[node.ref]?.takeIf { it.editable || it.clickable }
            val closest = direct ?: parent
            val exact = node.ref in labels || sequenceOf(node.text, node.description, node.hintText)
                .filterNotNull().any { it.trim().lowercase() in APP_SEARCH_LABELS }
            if (exact) {
                node.ref?.let(treeLabels::add)
                addEntry(node.ref, node.bounds, closest)
            }
            node.children.forEach { visit(it, closest) }
        }
        screen.windows.filter { it.packageName == packageName }.forEach { window ->
            window.nodes.forEach { visit(it, null) }
        }
        labels.values.filter { it.ref !in treeLabels }.forEach { label ->
            addEntry(label.ref, label.bounds, label.takeIf { it.editable || it.clickable })
        }
        return entries.distinct()
    }

    private fun searchInput(screen: ScreenSnapshot): UiElement? {
        val editors = screen.elements.filter { it.usable() && it.editable }
        val focused = editors.filter { it.focused }
        if (focused.isNotEmpty()) return focused.singleOrNull()?.takeIf { field ->
            field.isSearchInput() && (field.searchLabels().any(APP_SEARCH_LABELS::contains) ||
                preTapFocus?.copy(ref = field.ref) != field)
        }
        return editors.singleOrNull()?.takeIf { !startedOnSearchPage && isSearchPage(screen) && it.isSearchInput() }
    }

    private fun isSearchPage(screen: ScreenSnapshot): Boolean =
        !onAppList(screen) && screen.elements.any {
            it.usable() && !it.editable && !it.clickable && it.searchLabels().any(SEARCH_INPUT_LABELS::contains)
        }

    private fun UiElement.isSearchInput() =
        searchField || searchLabels().any(SEARCH_INPUT_LABELS::contains) ||
            resourceId?.contains("search", ignoreCase = true) == true

    private fun results(screen: ScreenSnapshot): List<UiElement> {
        val labels = screen.elements.filter { it.usable() && !it.editable && !it.hint && it.name.trim() == query }
        val labelRefs = labels.mapTo(mutableSetOf()) { it.ref }
        val owners = mutableMapOf<String, String>()
        fun visit(node: UiTreeNode, parent: String?) {
            if (!node.enabled || node.secret || node.editable) return
            val row = node.ref?.takeIf { node.clickable } ?: parent
            if (node.ref in labelRefs && row != null) owners[requireNotNull(node.ref)] = row
            node.children.forEach { visit(it, row) }
        }
        screen.windows.filter { it.packageName == packageName }.forEach { window ->
            window.nodes.forEach { visit(it, null) }
        }
        val elements = screen.elements.associateBy { it.ref }
        return labels.map { label ->
            elements[owners[label.ref]]?.takeIf { it.usable() && it.clickable && !it.editable } ?: label
        }.distinctBy { it.ref }
    }

    private fun UiElement.usable() = !secret && UiStates.DISABLED !in states
    private fun UiElement.searchLabels() = listOfNotNull(name, placeholder).map { it.trim().lowercase() }

    private fun entryFailed(detail: String): Nothing? =
        failed("搜索入口定位失败：$detail", canContinue = true)

    private fun failed(message: String, canContinue: Boolean = false): Nothing? {
        failure = Failure(message, canContinue)
        stage = Stage.Finished
        return null
    }

    private fun call(step: Int, tool: String, ref: String, snapshotId: String, text: String? = null) =
        Part.ToolCall("app-search-$step", tool, buildJsonObject {
            put("ref", ref)
            put("snapshotId", snapshotId)
            text?.let { put("text", it) }
        }.toString())

    companion object {
        private const val SEARCH_REGION_BOTTOM = 333
        private val APP_SEARCH_LABELS = setOf("搜索应用", "查找应用", "应用搜索", "search apps", "search applications")
        private val APP_LIST_LABELS = setOf("常用应用设置", "应用列表", "全部应用", "应用中心", "应用市场")
        private val SEARCH_INPUT_LABELS = APP_SEARCH_LABELS + setOf("搜索", "查找", "search")
        private val REQUEST = Regex("""(?:查找到|找到|查找|搜索|定位)\s*(?:「([^」]+)」|『([^』]+)』|“([^”]+)”|([^，。；、！？,;!\n]+?))(?=\s*(?:并|然后|之后|再(?:打开|进入)|[，。；！？,;!\n]|$))""")
        private val APP_NAME = Regex("""[\p{L}\p{N}][\p{L}\p{N} _·-]{0,39}""")
        private val APPLICATION_SECTIONS = setOf("应用", "apps", "applications")
        private val GENERIC = setOf("应用", "目标应用", "一个应用", "对应应用", "指定应用", "应用列表", "搜索框", "入口")

        fun fromNativeResults(screen: ScreenSnapshot, query: String): ExplorationAppSearch? {
            val packageName = screen.packageName ?: return null
            val search = ExplorationAppSearch(packageName, query)
            with(search) {
                if (!valid(screen) || ExplorationWebView.region(screen, requireIncomplete = false) != null) return null
                val field = screen.elements.singleOrNull {
                    it.usable() && it.editable && !it.hint && it.name.trim() == query
                } ?: return null
                if (!field.isSearchInput()) return null
                val appSection = screen.elements.any {
                    it.usable() && !it.editable && !it.hint && it.name.trim().lowercase() in APPLICATION_SECTIONS
                }
                if (!appSection || results(screen).singleOrNull()?.clickable != true) return null
                stage = Stage.Result
            }
            return search
        }

        fun forTask(packageName: String, task: String): ExplorationAppSearch? {
            val command = task.substringBefore("\nTest task id:").substringBefore("\n\nRequired steps:")
            if (Regex("""(?:不要|无需|不必|别)\s*(?:打开|进入)|(?:只|仅)\s*(?:搜索|查找)""").containsMatchIn(command)) return null
            val matches = REQUEST.findAll(command).mapNotNull { match ->
                val before = command.take(match.range.first)
                if (Regex("""(?:不要|无需|不必|别)\s*$""").containsMatchIn(before)) return@mapNotNull null
                match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.trim()?.takeIf {
                    APP_NAME.matches(it) && it !in GENERIC &&
                        (match.groupValues[4].isBlank() || it.endsWith("应用") || '-' in it || match.value.startsWith("查找到"))
                }
            }.distinct().toList()
            return matches.singleOrNull()?.let { ExplorationAppSearch(packageName, it) }
        }
    }
}
