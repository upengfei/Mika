package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.ui.theme.MikaIcons

@Composable
internal fun ExplorationAppPicker(
    installedApps: Result<List<Pair<String, String>>>?,
    selectedPackage: String,
    onSelect: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(installedApps, query) {
        val term = query.trim()
        installedApps?.getOrNull().orEmpty().filter { (packageName, label) ->
            label.contains(term, ignoreCase = true) || packageName.contains(term, ignoreCase = true)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mp_explore_choose_app)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchField(query, { query = it }, stringResource(R.string.mp_explore_search_apps))
                when {
                    installedApps == null -> EmptyNote(stringResource(R.string.mp_explore_scanning_apps))
                    installedApps.isFailure -> EmptyNote(stringResource(R.string.mp_explore_scan_failed))
                    installedApps.getOrNull().isNullOrEmpty() -> EmptyNote(stringResource(R.string.mp_explore_no_apps))
                    matches.isEmpty() -> EmptyNote(stringResource(R.string.mp_explore_no_matching_apps))
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(matches, key = { it.first }) { (packageName, label) ->
                            ListRow(
                                if (packageName == selectedPackage) MikaIcons.Check else MikaIcons.Apps,
                                label.ifBlank { packageName },
                                subtitle = packageName,
                                onClick = { onSelect(packageName) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (installedApps?.isFailure == true) {
                TextButton(onClick = onRetry) { Text(stringResource(R.string.mp_explore_retry_scan)) }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
