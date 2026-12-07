package com.wangzan101.mika.core.replay

import com.wangzan101.mika.core.automation.TestAssertionSpec
import com.wangzan101.mika.core.automation.TestLiteralEvidence
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.UiElement
import com.wangzan101.mika.core.uistate.UiTreeNode

/** Window-scoped evidence. Visible text belonging to the page underneath is never used here. */
internal data class TestPopupEvidence(
    val id: String,
    val owner: String?,
    val text: List<String>,
    val buttons: List<String>,
    val refs: Set<String>,
    val bounds: List<Int>,
    val modal: Boolean,
    val readable: Boolean,
) {
    fun matches(rule: TestAssertionSpec, defaultOwner: String): Boolean =
        readable && owner == (rule.popupPackage ?: defaultOwner) &&
            (rule.expectedText == null || TestLiteralEvidence.contains(rule.expectedText, text)) &&
            (rule.popupButton == null || TestLiteralEvidence.contains(rule.popupButton, buttons))

    fun samePopup(other: TestPopupEvidence): Boolean =
        id == other.id && owner == other.owner && text == other.text && buttons == other.buttons

    fun blocks(target: UiElement): Boolean {
        if (target.ref in refs) return false
        if (modal) return true
        if (bounds.size != 4 || target.bounds.size != 4) return false
        val x = (target.bounds[0] + target.bounds[2]) / 2
        val y = (target.bounds[1] + target.bounds[3]) / 2
        return x in bounds[0] until bounds[2] && y in bounds[1] until bounds[3]
    }

    companion object {
        fun read(screen: ScreenSnapshot): List<TestPopupEvidence> = buildList {
            screen.web?.dialog?.let {
                add(TestPopupEvidence("web", screen.packageName, listOf(it.message), emptyList(),
                    emptySet(), emptyList(), modal = true, readable = true))
            }
            val ordered = screen.windows.sortedByDescending { it.layer }
            for ((index, window) in ordered.withIndex()) {
                val lowerApp = ordered.drop(index + 1).any { it.type == "application" }
                val ownersMatch = window.packageName == screen.packageName
                val overlay = lowerApp && (window.type == "application" ||
                    (window.type == "system" && (window.active || window.focused)))
                if (overlay) {
                    add(fromNodes("window:${window.id}", window.packageName, window.nodes, window.title,
                        modal = window.focused || window.active))
                } else if (ownersMatch) {
                    window.nodes.flatMap(::dialogNodes).forEachIndexed { dialogIndex, node ->
                        add(fromNodes("window:${window.id}:dialog:$dialogIndex", window.packageName,
                            listOf(node), title = null, modal = true))
                    }
                }
            }
        }

        private fun dialogNodes(node: UiTreeNode): List<UiTreeNode> =
            if (node.role.lowercase() in setOf("dialog", "alertdialog", "popupwindow")) listOf(node)
            else node.children.flatMap(::dialogNodes)

        private fun fromNodes(id: String, owner: String?, nodes: List<UiTreeNode>, title: String?,
            modal: Boolean): TestPopupEvidence {
            val flattened = nodes.asSequence().flatMap { descendants(it) }.toList()
            val public = flattened.filterNot { it.secret || it.editable }
            fun labels(node: UiTreeNode): List<String> = listOfNotNull(node.text, node.description).filter(String::isNotBlank)
            val text = listOfNotNull(title) + public.flatMap(::labels)
            val buttons = public.filter { it.enabled && (it.clickable || it.role.endsWith("Button", ignoreCase = true)) }
                .flatMap { button ->
                    if (labels(button).isNotEmpty()) labels(button)
                    else button.children.filterNot { it.secret || it.editable }.flatMap(::labels)
                }
            val bounds = nodes.map { it.bounds }.firstOrNull { it.size == 4 }.orEmpty()
            return TestPopupEvidence(id, owner, text, buttons, flattened.mapNotNull { it.ref }.toSet(), bounds, modal,
                readable = owner != null && nodes.isNotEmpty() && text.any(String::isNotBlank))
        }

        private fun descendants(node: UiTreeNode): Sequence<UiTreeNode> =
            sequenceOf(node) + node.children.asSequence().flatMap(::descendants)
    }
}
