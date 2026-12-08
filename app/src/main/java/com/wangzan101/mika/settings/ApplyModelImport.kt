package com.wangzan101.mika.settings

import kotlinx.coroutines.withTimeoutOrNull

internal enum class ModelImportCheck { Connected, NoKey, Account, NoTools, Failed, TimedOut }

internal data class ModelImportResult(val checks: Map<String, ModelImportCheck>, val saved: Boolean)

internal class ModelImportChanged : IllegalStateException()

internal suspend fun ProviderStore.testAndImportModelConfig(plan: ProviderStore.ModelImport): ModelImportResult {
    if (!modelImportCurrent(plan)) throw ModelImportChanged()
    val checks = plan.probes.associate { target ->
        val p = target.provider
        val m = target.model
        m.id to if (p.accountBased) {
            ModelImportCheck.Account
        } else {
            val key = modelImportKey(plan, p.id) ?: return@associate m.id to ModelImportCheck.NoKey
            when (withTimeoutOrNull(15_000L) {
                probe(p.kind, p.baseUrl, key, p.sessionHeader, m.model, target.endpoint, m.capabilities,
                    requireTool = target.needsTools, followRedirects = false)
            }) {
                null -> ModelImportCheck.TimedOut
                ProbeResult.ToolCalled -> ModelImportCheck.Connected
                ProbeResult.NoToolCall -> if (target.needsTools) ModelImportCheck.NoTools else ModelImportCheck.Connected
                is ProbeResult.Failed -> ModelImportCheck.Failed
            }
        }
    }
    val failure = checks.values.any { it == ModelImportCheck.NoTools || it == ModelImportCheck.Failed || it == ModelImportCheck.TimedOut }
    if (failure) return ModelImportResult(checks, saved = false)
    val verified = checks.filterValues { it == ModelImportCheck.Connected }.keys
    if (!saveModelImport(plan, verified)) throw ModelImportChanged()
    return ModelImportResult(checks, saved = true)
}
