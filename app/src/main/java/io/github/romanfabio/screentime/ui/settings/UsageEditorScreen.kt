package io.github.romanfabio.screentime.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import io.github.romanfabio.screentime.R
import io.github.romanfabio.screentime.container
import io.github.romanfabio.screentime.data.repo.EditorApp
import io.github.romanfabio.screentime.ui.components.AppIcon
import io.github.romanfabio.screentime.ui.formatDuration
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageEditorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = context.container.dashboard
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<EditorApp>>(emptyList()) }
    var selected by remember { mutableStateOf<EditorApp?>(null) }
    var hours by remember { mutableStateOf("0") }
    var minutes by remember { mutableStateOf("0") }
    var loading by remember { mutableStateOf(true) }
    val today = LocalDate.now()

    suspend fun reload() {
        apps = withContext(Dispatchers.IO) { repo.editorApps(today) }
        loading = false
    }

    LaunchedEffect(today) { reload() }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.editor_title)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.editor_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (loading) {
                item { Text(stringResource(R.string.editor_loading)) }
            } else if (apps.isEmpty()) {
                item { Text(stringResource(R.string.editor_empty)) }
            } else {
                items(apps, key = { it.packageName }) { app ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppIcon(app.packageName, size = 40.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(app.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (app.excluded) stringResource(R.string.editor_excluded)
                                else formatDuration(app.foregroundMs) + if (app.overrideMs != null) " · " + stringResource(R.string.editor_manual) else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = app.excluded,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    withContext(Dispatchers.IO) { repo.setExcluded(app.packageName, enabled) }
                                    reload()
                                }
                            },
                        )
                        TextButton(
                            enabled = !app.excluded,
                            onClick = {
                                val initial = app.overrideMs ?: app.foregroundMs
                                hours = (initial / 3_600_000L).toString()
                                minutes = ((initial % 3_600_000L) / 60_000L).toString()
                                selected = app
                            },
                        ) { Text(stringResource(R.string.editor_edit)) }
                    }
                }
            }
        }
    }

    selected?.let { app ->
        val validHours = hours.toLongOrNull()
        val validMinutes = minutes.toLongOrNull()
        val valid = validHours != null && validMinutes != null &&
            validHours in 0L..24L && validMinutes in 0L..59L && (validHours < 24 || validMinutes == 0L)
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(stringResource(R.string.editor_dialog_title, app.label)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.editor_dialog_hint))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hours,
                            onValueChange = { hours = it.filter(Char::isDigit).take(2) },
                            label = { Text(stringResource(R.string.editor_hours)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = minutes,
                            onValueChange = { minutes = it.filter(Char::isDigit).take(2) },
                            label = { Text(stringResource(R.string.editor_minutes)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = valid,
                    onClick = {
                        val value = (validHours!! * 60L + validMinutes!!) * 60_000L
                        scope.launch {
                            withContext(Dispatchers.IO) { repo.setDailyOverride(app.packageName, today, value) }
                            reload()
                            selected = null
                        }
                    },
                ) { Text(stringResource(R.string.editor_save)) }
            },
            dismissButton = {
                Row {
                    if (app.overrideMs != null) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { repo.setDailyOverride(app.packageName, today, null) }
                                    reload()
                                    selected = null
                                }
                            },
                        ) { Text(stringResource(R.string.editor_reset)) }
                    }
                    TextButton(onClick = { selected = null }) { Text(stringResource(R.string.action_cancel)) }
                }
            },
        )
    }
}
