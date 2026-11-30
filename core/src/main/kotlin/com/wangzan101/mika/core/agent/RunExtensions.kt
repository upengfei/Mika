package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.knowledge.GuideCatalog
import com.wangzan101.mika.core.replay.Route
import com.wangzan101.mika.core.replay.RouteChoice

/** Optional product policy. Mika defaults retain the existing execution and learning behavior. */
interface RunExtensions {
    fun guideIndex(catalog: GuideCatalog, task: String, installed: List<Pair<String, String>>): String? = GuideRecommender.index(catalog, task)
    fun explicitReplay(task: String): RouteChoice? = null
    fun explorationTarget(task: String): String? = null
    fun fixedRegression(task: String): Boolean = false
    suspend fun directReplay(task: String): Boolean = false
    suspend fun allowReplay(task: String, route: Route): Boolean = true
    suspend fun completeReplay(task: String, route: Route): TaskState.Succeeded? = null
    fun acceptedCompletion(end: TaskState.Succeeded) = Unit

    object None : RunExtensions
}
