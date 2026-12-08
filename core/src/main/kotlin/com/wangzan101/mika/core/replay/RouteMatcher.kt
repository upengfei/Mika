package com.wangzan101.mika.core.replay

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.knowledge.KnowledgeStore
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.decision.DecisionModel
import com.wangzan101.mika.core.decision.DecisionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.regex.Pattern
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 选中的路线和本次原话里的槽值(按 `{1}`、`{2}` 的顺序)。 */
data class RouteChoice(
    val route: Route,
    val slots: List<String>,
    val explicitSteps: Boolean = false,
    val checkpoints: Map<Int, List<com.wangzan101.mika.core.automation.TestAssertionSpec>> = emptyMap(),
)

/**
 * 任务开始时找一条以往成功的路线:先按 App 与字面相似度取候选,再用一次模型调用(没有候选就不调)选定并抽出槽值。
 * 代码再核一遍:槽值个数要对,且每个都是本次原话里逐字出现的一段。[store] 也供循环更新路线计数。
 */
class RouteMatcher(
    private val model: ChatModel,
    val store: RouteStore,
    private val knowledge: KnowledgeStore?,
    private val decision: DecisionModel? = null,
    private val onDecision: (String) -> Unit = {},
) {

    fun candidates(goal: String, limit: Int = 5): List<Route> {
        val apps = knowledge?.matchTask(goal, Int.MAX_VALUE)?.flatMap { it.packages }?.toSet().orEmpty()
        val g = bigrams(normalizeTestExecutionId(goal))
        return store.all().filter { !it.disabled }
            .map { it to jaccard(g, bigrams(SLOT.replace(normalizeTestExecutionId(it.template), "\u0000"))) }
            .filter { (r, sim) -> sim >= MIN_SIMILARITY || r.packages.any(apps::contains) }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    suspend fun choose(goal: String): RouteChoice? {
        val pinnedId = TEST_ROUTE_ID.find(goal)?.groupValues?.get(1)
        if (pinnedId != null) {
            val pinned = store.all().firstOrNull { it.id == pinnedId && !it.disabled } ?: return null
            return exactChoice(pinned, goal)
        }
        val list = candidates(goal)
        if (list.isEmpty()) return null
        if (decision != null) {
            // 只把参数可由原话唯一确定的路线交给决策模型,不用它生成文字。
            // 歧义模板、无匹配、服务失败或不确定均保留原模型抽取和原来的严格校验。
            val choices = list.mapNotNull { route -> RouteSlots.extract(route, goal)?.let { validated(route, it, goal) } }
            if (choices.isNotEmpty()) {
                val routesById = choices.mapIndexed { i, c -> "route_$i" to c }.toMap()
                val options = routesById.mapValues { it.value.route.template } +
                    ("skip" to "Do not reuse a route; let the main model plan this request.")
                val picked = try {
                    withTimeoutOrNull(10_000L) {
                        decision.choose(buildJsonObject {
                            put("currentRequest", goal)
                            put("routes", buildJsonObject {
                                routesById.forEach { (id, c) -> put(id, buildJsonObject {
                                    put("template", c.route.template)
                                    put("boundParameters", JsonArray(c.slots.map(::JsonPrimitive)))
                                    put("tools", JsonArray(c.route.steps.map { JsonPrimitive(it.tool) }))
                                }) }
                            })
                        }, Prompts.role("route_decision"), options,
                            "Does at least one supplied route fulfill the entire currentRequest without adding an action, dropping a constraint, or changing its meaning?")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val confident = picked != null && picked.probability.isFinite() &&
                    picked.probability in DecisionPolicy.MIN_PROBABILITY..1.0
                if (confident && picked?.choice == "skip") {
                    onDecision("skipped")
                    return null
                }
                if (confident && picked != null && picked.choice in routesById &&
                    picked.applicable?.let { it.isFinite() && it in DecisionPolicy.MIN_APPLICABLE..1.0 } == true) {
                    onDecision("selected")
                    return routesById.getValue(picked.choice)
                }
                onDecision("fallback")
            }
        }
        val text = list.withIndex().joinToString("\n", "用户原话:$goal\n\n做法模板:\n") { (i, r) -> "${i + 1}. ${r.template}" }
        val reply = try {
            withTimeoutOrNull(TIMEOUT_MS) { model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(text)), Author.Mika)), emptyList()) } ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }, list, goal)
    }

    companion object {
        const val MIN_SIMILARITY = 0.3
        const val TIMEOUT_MS = 20_000L
        private val SLOT = Regex("\\{\\d+\\}")
        private val SLOT_N = Regex("\\{(\\d+)\\}")
        private val TEST_EXECUTION_ID = Regex("(?m)^Test execution id: [A-Za-z0-9-]+\\s*$")
        private val TEST_ROUTE_ID = Regex("(?m)^Test route id: ([A-Za-z0-9_-]+)\\s*$")

        private val TEST_REGRESSION_MODE = Regex("(?m)^Test run mode: Regression[ \t]*\n?")
        private fun normalizeTestExecutionId(task: String): String =
            TEST_EXECUTION_ID.replace(TEST_REGRESSION_MODE.replace(task, ""), "").trimEnd()

        private fun squash(s: String) = s.filterNot { it.isWhitespace() }

        private fun occurrences(s: String, v: String): Int {
            var n = 0; var i = s.indexOf(v)
            while (i >= 0) { n++; i = s.indexOf(v, i + 1) }
            return n
        }

        val PROMPT: String by lazy { Prompts.role("route_match") }

        internal fun parse(text: String, list: List<Route>, goal: String): RouteChoice? {
            val start = text.indexOf('{'); val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val o = try { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject } catch (e: Exception) { null } ?: return null
            val pick = o["route"]
            if (pick == null || pick is JsonNull) return null
            val idx = (pick as? JsonPrimitive)?.intOrNull ?: return null
            val route = list.getOrNull(idx - 1) ?: return null
            val slots = (o["slots"] as? JsonArray ?: JsonArray(emptyList())).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: return null }
            return validated(route, slots, goal)
        }

        internal fun validated(route: Route, slots: List<String>, goal: String): RouteChoice? {
            if (slots.size != route.slots) return null
            // 每个槽值在原话里恰好出现一次,且把槽值填回模板要正好得到原话:槽的边界和模板的固定文字对齐
            // (「张三」不能从「张三丰」里抠出来)
            if (slots.any { it.isBlank() || occurrences(goal, it) != 1 }) return null
            var unknown = false
            val filled = SLOT_N.replace(route.template) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { unknown = true; "" } }
            if (unknown || squash(normalizeTestExecutionId(filled)) != squash(normalizeTestExecutionId(goal))) return null
            return RouteChoice(route, slots)
        }

        /** Explicit test-case binding: match the saved template locally and skip route-selection inference. */
        internal fun exactChoice(route: Route, goal: String): RouteChoice? {
            val routeFreeGoal = normalizeTestExecutionId(TEST_ROUTE_ID.replace(goal, "").trimEnd())
            val routeTemplate = normalizeTestExecutionId(route.template)
            val slotsInTemplate = SLOT_N.findAll(routeTemplate).toList()
            val indexes = slotsInTemplate.map { it.groupValues[1].toIntOrNull() ?: return null }
            if (indexes.any { it !in 1..route.slots } || indexes.toSet() != (1..route.slots).toSet()) return null
            val regex = buildString {
                append('^')
                var cursor = 0
                slotsInTemplate.forEach { slot ->
                    append(Pattern.quote(routeTemplate.substring(cursor, slot.range.first)))
                    append("(.+?)")
                    cursor = slot.range.last + 1
                }
                append(Pattern.quote(routeTemplate.substring(cursor)))
                append('$')
            }.toRegex(RegexOption.DOT_MATCHES_ALL)
            val match = regex.matchEntire(routeFreeGoal) ?: return null
            val values = mutableMapOf<Int, String>()
            slotsInTemplate.forEachIndexed { index, slot ->
                val slotNumber = indexes[index]
                val value = match.groupValues[index + 1]
                if (value.isBlank() || values[slotNumber]?.let { it != value } == true) return null
                values[slotNumber] = value
            }
            val slots = (1..route.slots).map { values[it] ?: return null }
            var unknown = false
            val filled = SLOT_N.replace(routeTemplate) { token ->
                slots.getOrNull(token.groupValues[1].toIntOrNull()?.minus(1) ?: -1) ?: run { unknown = true; "" }
            }
            if (unknown || filled != routeFreeGoal) return null
            return RouteChoice(route, slots)
        }

        /** 字符二元组;占位符(\u0000)切断前后。 */
        internal fun bigrams(s: String): Set<String> =
            s.lowercase().filterNot { it.isWhitespace() }.windowed(2).filter { '\u0000' !in it }.toSet()

        internal fun jaccard(a: Set<String>, b: Set<String>): Double =
            if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    }
}
