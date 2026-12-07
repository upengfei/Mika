package com.wangzan101.mika.core.automation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TestTaskContract(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String,
    val name: String = id,
    val command: String,
    val targetApp: String? = null,
    val steps: List<TestStepSpec> = emptyList(),
    val assertions: List<TestAssertionSpec> = emptyList(),
    val modelPolicy: TestModelPolicy = TestModelPolicy(),
    val sandbox: TestSandboxSpec? = null,
    val schedule: TestScheduleSpec? = null,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
data class TestStepSpec(
    val id: String,
    val instruction: String,
    val uiAction: TestUiAction? = null,
    val resourceId: String? = null,
    val beforeText: String? = null,
    val afterText: String? = null,
)

@Serializable
enum class TestUiAction {
    @SerialName("open") Open,
    @SerialName("reopen") Reopen,
    @SerialName("tap") Tap,
}

@Serializable
data class TestAssertionSpec(
    val id: String,
    val kind: TestAssertionKind,
    val description: String,
    val required: Boolean = true,
    /** HARD assertions compare this literal with fresh target-page evidence, never with an LLM verdict. */
    val expectedText: String? = null,
    /** When present, run this read-only assertion immediately after the named action. */
    val afterStepId: String? = null,
    val popup: TestPopupExpectation? = null,
    val popupPackage: String? = null,
    val popupButton: String? = null,
)

@Serializable
enum class TestPopupExpectation(val wire: String) {
    @SerialName("required") Required("required"),
    @SerialName("forbidden") Forbidden("forbidden"),
    @SerialName("allowed") Allowed("allowed"),
}

@Serializable
enum class TestAssertionKind {
    @SerialName("hard") HARD,
    @SerialName("soft") SOFT,
}

@Serializable
data class TestModelPolicy(
    val model: String = "",
    val promptVersion: String = "",
)

@Serializable
data class TestSandboxSpec(
    val name: String = "",
    val cleanup: String = "retain",
)

@Serializable
data class TestScheduleSpec(
    val intervalMinutes: Int? = null,
)

enum class TestTaskFormat { JSON, YAML }

object TestTaskContracts {
    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = false
        explicitNulls = false
        prettyPrint = true
    }
    private val idPattern = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")

    fun parse(text: String, format: TestTaskFormat? = null): TestTaskContract {
        val actual = format ?: detectFormat(text)
        return when (actual) {
            TestTaskFormat.JSON -> json.decodeFromString(TestTaskContract.serializer(), text)
            TestTaskFormat.YAML -> YamlTestTaskParser.parse(text)
        }
    }

    fun encode(contract: TestTaskContract, format: TestTaskFormat): String = when (format) {
        TestTaskFormat.JSON -> json.encodeToString(TestTaskContract.serializer(), contract)
        TestTaskFormat.YAML -> buildString {
            fun quote(value: String) = kotlinx.serialization.json.JsonPrimitive(value).toString()
            appendLine("schemaVersion: ${contract.schemaVersion}")
            appendLine("id: ${quote(contract.id)}")
            appendLine("name: ${quote(contract.name)}")
            appendLine("command: ${quote(contract.command)}")
            contract.targetApp?.let { appendLine("targetApp: ${quote(it)}") }
            if (contract.steps.isNotEmpty()) {
                appendLine("steps:")
                contract.steps.forEach { step ->
                    appendLine("  - id: ${quote(step.id)}\n    instruction: ${quote(step.instruction)}")
                    step.uiAction?.let { appendLine("    uiAction: ${it.name.lowercase()}") }
                    step.resourceId?.let { appendLine("    resourceId: ${quote(it)}") }
                    step.beforeText?.let { appendLine("    beforeText: ${quote(it)}") }
                    step.afterText?.let { appendLine("    afterText: ${quote(it)}") }
                }
            }
            if (contract.assertions.isNotEmpty()) {
                appendLine("assertions:")
                contract.assertions.forEach {
                    appendLine("  - id: ${quote(it.id)}\n    kind: ${it.kind.name.lowercase()}\n    description: ${quote(it.description)}\n    required: ${it.required}")
                    it.expectedText?.let { text -> appendLine("    expectedText: ${quote(text)}") }
                    it.afterStepId?.let { stepId -> appendLine("    afterStepId: ${quote(stepId)}") }
                    it.popup?.let { mode -> appendLine("    popup: ${mode.wire}") }
                    it.popupPackage?.let { pkg -> appendLine("    popupPackage: ${quote(pkg)}") }
                    it.popupButton?.let { button -> appendLine("    popupButton: ${quote(button)}") }
                }
            }
            appendLine("modelPolicy:\n  model: ${quote(contract.modelPolicy.model)}\n  promptVersion: ${quote(contract.modelPolicy.promptVersion)}")
            contract.sandbox?.let { appendLine("sandbox:\n  name: ${quote(it.name)}\n  cleanup: ${quote(it.cleanup)}") }
            contract.schedule?.intervalMinutes?.let { appendLine("schedule:\n  intervalMinutes: $it") }
        }
    }

    fun validate(contract: TestTaskContract): List<String> = buildList {
        if (contract.schemaVersion != TestTaskContract.CURRENT_SCHEMA_VERSION) {
            add("schemaVersion ${contract.schemaVersion} is unsupported")
        }
        if (!idPattern.matches(contract.id)) add("id must match ${idPattern.pattern}")
        if (contract.command.isBlank()) add("command must not be blank")
        if (contract.steps.any { it.id.isBlank() || it.instruction.isBlank() }) add("steps must have non-blank id and instruction")
        if (contract.steps.map { it.id }.distinct().size != contract.steps.size) add("step ids must be unique")
        if (contract.steps.any { it.uiAction == TestUiAction.Tap && it.resourceId.isNullOrBlank() }) {
            add("tap steps need a unique resourceId")
        }
        if (contract.steps.any { it.uiAction != null } &&
            (contract.targetApp.isNullOrBlank() || contract.steps.any { it.uiAction == null } ||
                contract.steps.firstOrNull()?.uiAction !in setOf(TestUiAction.Open, TestUiAction.Reopen))) {
            add("structured UI steps need a targetApp, a structured action on every step and an opening step")
        }
        if (contract.assertions.any { it.id.isBlank() || it.description.isBlank() }) add("assertions must have non-blank id and description")
        if (contract.assertions.any { it.expectedText != null && it.expectedText.isBlank() }) add("assertion expectedText must not be blank")
        val ordered = contract.assertions.filter { it.afterStepId != null }
        if (ordered.any { assertion -> contract.steps.none { it.id == assertion.afterStepId && it.uiAction != null } }) {
            add("步骤断言必须关联一个有固定操作的步骤。")
        }
        if (ordered.any { it.kind != TestAssertionKind.HARD || (it.popup == null && it.expectedText.isNullOrBlank()) }) {
            add("步骤断言必须配置客观预期文字。")
        }
        if (contract.assertions.any { it.popup != null && (it.afterStepId == null ||
                (it.expectedText.isNullOrBlank() && it.popupButton.isNullOrBlank())) }) {
            add("弹窗断言须关联固定操作，并填写弹窗文字或按钮文字。")
        }
        if (contract.assertions.any { it.popupPackage?.isBlank() == true || it.popupButton?.isBlank() == true ||
                (it.popup == null && (it.popupPackage != null || it.popupButton != null)) }) {
            add("弹窗来源和按钮须配置在弹窗断言中。")
        }
        contract.assertions.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach { add("duplicate assertion id: $it") }
        contract.schedule?.intervalMinutes?.let { if (it <= 0) add("schedule.intervalMinutes must be positive") }
        if (contract.modelPolicy.model.isBlank()) add("modelPolicy.model must not be blank")
        if (contract.modelPolicy.promptVersion.isBlank()) add("modelPolicy.promptVersion must not be blank")
    }

    fun requireValid(contract: TestTaskContract): TestTaskContract = validate(contract).takeIf { it.isEmpty() }?.let { contract }
        ?: error(validate(contract).joinToString("; "))

    private fun detectFormat(text: String): TestTaskFormat = text.trimStart().let { if (it.startsWith("{") || it.startsWith("[")) TestTaskFormat.JSON else TestTaskFormat.YAML }
}
