package com.wangzan101.mika.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.wangzan101.mika.R
import com.wangzan101.mika.settings.ModelConfigFile
import com.wangzan101.mika.settings.ModelImportChanged
import com.wangzan101.mika.settings.ModelImportCheck
import com.wangzan101.mika.settings.ModelImportResult
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.settings.accountBased
import com.wangzan101.mika.settings.testAndImportModelConfig
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ModelConfigTransfer(store: ProviderStore, canExport: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportOptions by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf<ModelConfigFile.Document.Locked?>(null) }
    var pendingExport by remember { mutableStateOf<ByteArray?>(null) }
    var plan by remember { mutableStateOf<ProviderStore.ModelImport?>(null) }
    var result by remember { mutableStateOf<ModelImportResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var passwordError by remember { mutableStateOf<Int?>(null) }

    fun <T> work(error: (Exception) -> Unit = { notice = modelFileError(it) }, block: suspend () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                done(withContext(Dispatchers.IO) { block() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error(e)
            } finally {
                busy = false
            }
        }
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work(block = {
            val document = checkNotNull(context.contentResolver.openInputStream(uri)).use(ModelConfigFile::read)
            when (document) {
                is ModelConfigFile.Document.Plain -> store.prepareModelImport(document.contents) to null
                is ModelConfigFile.Document.Locked -> null to document
            }
        }) { (prepared, encrypted) ->
            result = null
            passwordError = null
            plan = prepared
            locked = encrypted
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val bytes = pendingExport
        pendingExport = null
        if (uri != null) work(block = {
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(checkNotNull(bytes)) }
        }) { notice = R.string.shike_model_export_done }
    }

    fun export(password: CharArray?) {
        work(error = {
            notice = if (it is ModelConfigFile.InvalidFile && it.reason == ModelConfigFile.Error.Invalid) {
                R.string.shike_model_file_export_invalid
            } else modelFileError(it)
        }, block = {
            try {
                ModelConfigFile.write(store.exportModelConfig(password != null), password)
            } finally {
                password?.fill('\u0000')
            }
        }) { bytes ->
            pendingExport = bytes
            create.launch(if (password == null) "shike-model-config.json" else "shike-model-config-encrypted.json")
        }
    }

    GroupLabel(stringResource(R.string.shike_model_transfer))
    GroupCard {
        ListRow(MikaIcons.Download, stringResource(R.string.shike_model_import), stringResource(R.string.shike_model_import_sub),
            first = true, onClick = { if (!busy) open.launch(arrayOf("*/*")) }) { RowChevron() }
        if (canExport) {
            ListRow(MikaIcons.Route, stringResource(R.string.shike_model_export), stringResource(R.string.shike_model_export_sub),
                onClick = { if (!busy) exportOptions = true }) { RowChevron() }
        }
    }

    if (exportOptions) {
        MikaDialog(
            onDismissRequest = { exportOptions = false },
            title = { Text(stringResource(R.string.shike_model_export)) },
            text = { Text(stringResource(R.string.shike_model_export_info)) },
            confirmButton = {
                TextButton(onClick = { exportOptions = false; export(null) }) {
                    Text(stringResource(R.string.shike_model_export_plain))
                }
            },
            dismissButton = {
                TextButton(onClick = { exportOptions = false; exportPassword = true }) {
                    Text(stringResource(R.string.shike_model_export_private))
                }
            },
        )
    }
    if (exportPassword) {
        ModelTransferPassword(
            exporting = true, busy = busy, error = null,
            dismiss = { exportPassword = false },
            submit = { exportPassword = false; export(it) },
        )
    }
    locked?.let { encrypted ->
        ModelTransferPassword(
            exporting = false, busy = busy, error = passwordError,
            dismiss = { locked = null; passwordError = null },
            submit = { password ->
                passwordError = null
                work(error = { passwordError = modelFileError(it) }, block = {
                    try {
                        store.prepareModelImport(ModelConfigFile.unlock(encrypted, password))
                    } finally {
                        password.fill('\u0000')
                    }
                }) {
                    locked = null
                    plan = it
                }
            },
        )
    }

    plan?.let { prepared ->
        ModelImportPreview(prepared, result, busy, onDismiss = { plan = null; result = null }) {
            result = null
            work(error = {
                plan = null
                notice = if (it is ModelImportChanged) R.string.shike_model_import_changed else modelFileError(it)
            }, block = { store.testAndImportModelConfig(prepared) }) { outcome ->
                if (outcome.saved) {
                    plan = null
                    val needsCredentials = prepared.fileProviders.any {
                        it.id !in prepared.existingKeys && it.id !in prepared.importedKeys
                    }
                    notice = if (needsCredentials) R.string.shike_model_import_done_partial else R.string.shike_model_import_done
                } else {
                    result = outcome
                }
            }
        }
    }

    notice?.let { message ->
        MikaDialog(
            onDismissRequest = { notice = null },
            title = { Text(stringResource(R.string.shike_model_transfer)) },
            text = { Text(stringResource(message)) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text(stringResource(R.string.ok_got_it)) } },
        )
    }
}

@Composable
private fun ModelTransferPassword(
    exporting: Boolean, busy: Boolean, error: Int?, dismiss: () -> Unit, submit: (CharArray) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val mismatch = exporting && confirmation.isNotEmpty() && confirmation != password
    val valid = password.length in ModelConfigFile.MIN_PASSWORD..ModelConfigFile.MAX_PASSWORD &&
        (!exporting || password == confirmation)
    MikaDialog(
        onDismissRequest = { if (!busy) dismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(if (exporting) R.string.shike_model_password_set else R.string.shike_model_password_enter)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (exporting) Text(stringResource(R.string.shike_model_password_hint))
                TransferPasswordField(password, { password = it }, R.string.shike_model_password, !busy)
                if (exporting) TransferPasswordField(confirmation, { confirmation = it }, R.string.shike_model_password_again, !busy)
                val message = error ?: R.string.shike_model_password_mismatch.takeIf { mismatch }
                if (message != null) Text(stringResource(message))
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, onClick = {
                val secret = password.toCharArray()
                password = ""
                confirmation = ""
                submit(secret)
            }) { Text(stringResource(if (exporting) R.string.shike_model_export else R.string.shike_model_unlock)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TransferPasswordField(value: String, change: (String) -> Unit, label: Int, enabled: Boolean) {
    OutlinedTextField(
        value,
        { if (it.length <= ModelConfigFile.MAX_PASSWORD) change(it) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
private fun ModelImportPreview(
    plan: ProviderStore.ModelImport, result: ModelImportResult?, busy: Boolean, onDismiss: () -> Unit, onSave: () -> Unit,
) {
    val testable = plan.probes.any { !it.provider.accountBased &&
        (it.provider.id in plan.existingKeys || it.provider.id in plan.importedKeys) }
    MikaDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.shike_model_import_preview)) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val info = when {
                    busy -> R.string.shike_model_import_busy
                    result?.saved == false -> R.string.shike_model_import_failed
                    plan.probes.isEmpty() -> R.string.shike_model_import_info_no_models
                    else -> R.string.shike_model_import_info
                }
                Text(stringResource(info))
                if (plan.probes.isNotEmpty()) {
                    val roles = plan.roles
                    val configs = plan.configs.associateBy(ProviderConfig::id)
                    val main = configs[roles.main]
                    Text(stringResource(R.string.shike_model_import_main,
                        main?.let { stringResource(R.string.shike_model_import_model_name, it.name, it.model) }
                            ?: stringResource(R.string.shike_model_import_main_kept)))
                    Text(stringResource(R.string.shike_model_import_vision, importRoleLabel(roles.vision, configs)))
                    Text(stringResource(R.string.shike_model_import_light, importRoleLabel(roles.light, configs)))
                    roles.mainFallbacks.forEach { id ->
                        configs[id]?.let { Text(stringResource(R.string.shike_model_import_fallback,
                            stringResource(R.string.shike_model_import_model_name, it.name, it.model))) }
                    }
                }
                plan.fileProviders.forEach { provider ->
                    val keyStatus = when {
                        provider.accountBased -> R.string.shike_model_import_account
                        provider.id in plan.existingKeys -> R.string.shike_model_import_key_kept
                        provider.id in plan.importedKeys -> R.string.shike_model_import_key_file
                        else -> R.string.shike_model_import_key_missing
                    }
                    Text(stringResource(R.string.shike_model_import_service, provider.name, provider.kind.protocol.wire),
                        fontWeight = FontWeight.SemiBold)
                    Text(provider.baseUrl)
                    Text(stringResource(keyStatus))
                    plan.probes.filter { it.provider.id == provider.id }.forEach { probe ->
                        Text(probe.model.model)
                        probe.endpoint?.let { Text(stringResource(R.string.shike_model_import_service, it.protocol.wire, it.baseUrl)) }
                        result?.checks?.get(probe.model.id)?.let { Text(stringResource(modelCheckCopy(it))) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onSave) {
                Text(stringResource(if (testable) R.string.shike_model_import_start else R.string.shike_model_import_save))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun importRoleLabel(choice: RoleChoice, configs: Map<String, ProviderConfig>): String = when (choice) {
    is RoleChoice.Model -> configs.getValue(choice.configId).let {
        stringResource(R.string.shike_model_import_model_name, it.name, it.model)
    }
    RoleChoice.SameAsMain -> stringResource(R.string.shike_model_import_main_same)
    RoleChoice.Off -> stringResource(R.string.shike_model_import_vision_off)
}

private fun modelCheckCopy(check: ModelImportCheck): Int = when (check) {
    ModelImportCheck.Connected -> R.string.shike_model_check_connected
    ModelImportCheck.NoKey -> R.string.shike_model_check_key
    ModelImportCheck.Account -> R.string.shike_model_check_account
    ModelImportCheck.NoTools -> R.string.shike_model_check_no_tools
    ModelImportCheck.Failed -> R.string.shike_model_check_failed
    ModelImportCheck.TimedOut -> R.string.shike_model_check_timeout
}

private fun modelFileError(e: Exception): Int = when ((e as? ModelConfigFile.InvalidFile)?.reason) {
    ModelConfigFile.Error.TooLarge -> R.string.shike_model_file_large
    ModelConfigFile.Error.Invalid -> R.string.shike_model_file_invalid
    ModelConfigFile.Error.Version -> R.string.shike_model_file_version
    ModelConfigFile.Error.Password -> R.string.shike_model_file_password_wrong
    null -> R.string.shike_model_file_io
}
