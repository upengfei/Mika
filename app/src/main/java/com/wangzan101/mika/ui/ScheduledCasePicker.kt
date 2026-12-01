package com.wangzan101.mika.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.trigger.ScheduledTestCase
import com.wangzan101.mika.testworkspace.TestCaseRepository
import com.wangzan101.mika.testworkspace.displayTestText
import com.wangzan101.mika.testworkspace.scheduledBinding
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.SearchField

@Composable
internal fun ScheduledCasePicker(context: Context, onDismiss: () -> Unit, onPick: (ScheduledTestCase, String) -> Unit) {
    val repository = remember(context) { TestCaseRepository.shared(context) }
    val projects = remember(repository) { repository.projects() }
    val suites = remember(projects) { projects.flatMap { repository.suites(it.id) } }
    var projectId by remember { mutableStateOf<String?>(null) }
    var suiteId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val shown = remember(projectId, suiteId, query) { repository.search(projectId, suiteId, query.trim()) }
        .filter { it.current.contract.targetApp != null }
    val allProjects = tr(R.string.mp_plan_all_projects)
    val allSuites = tr(R.string.mp_plan_all_suites)
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.mp_plan_pick_case)) },
        text = {
            Column {
                SearchField(query, { query = it }, tr(R.string.mp_plan_search_cases), modifier = Modifier.fillMaxWidth())
                Row {
                    CaseFilter(projects.firstOrNull { it.id == projectId }?.name ?: allProjects,
                        listOf(null to allProjects) + projects.map { it.id to it.name }, Modifier.weight(1f)) {
                        projectId = it
                        suiteId = null
                    }
                    CaseFilter(suites.firstOrNull { it.id == suiteId }?.name ?: allSuites,
                        listOf(null to allSuites) + suites.filter { projectId == null || it.projectId == projectId }.map { suite ->
                            suite.id to if (projectId != null) suite.name else "${projects.firstOrNull { it.id == suite.projectId }?.name} / ${suite.name}"
                        }, Modifier.weight(1f)) { suiteId = it }
                }
                if (shown.isEmpty()) Text(tr(R.string.mp_plan_no_matches))
                else LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(shown, key = { it.id }) { record ->
                        val title = tr(R.string.mp_plan_case_title, displayTestText(record.current.contract.name).take(100), record.currentVersion)
                        val project = projects.firstOrNull { it.id == record.projectId }?.name
                        val suite = suites.firstOrNull { it.id == record.suiteId }?.name
                        ListRow(null, title, listOfNotNull(project, suite).joinToString(" / "), onClick = {
                            onPick(record.current.scheduledBinding(record.id), title)
                        })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) } },
    )
}

@Composable
private fun CaseFilter(title: String, choices: List<Pair<String?, String>>, modifier: Modifier, onPick: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box(modifier) {
        TextButton(onClick = { expanded = true }) { Text("$title ▾", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; onPick(id) })
            }
        }
    }
}
