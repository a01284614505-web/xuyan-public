package me.rerere.rikkahub.ui.pages.extensions

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.document.LocalDocument
import me.rerere.document.NoPdfText
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import me.rerere.rikkahub.data.plugin.DocumentPlugin
import me.rerere.rikkahub.data.plugin.DocumentPlugin.State
import me.rerere.rikkahub.data.plugin.OcrConsent
import me.rerere.rikkahub.data.plugin.PdfSelection
import me.rerere.rikkahub.data.plugin.recognize
import me.rerere.rikkahub.ui.components.ui.CardGroup
import java.io.InputStream

private class PickLocal : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private class CreateLocal(mime: String) : ActivityResultContracts.CreateDocument(mime) {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun <T> Context.selected(uri: Uri, read: (String, String?, InputStream) -> T): T {
    require(uri.scheme == "content")
    val column = OpenableColumns.DISPLAY_NAME
    val name = contentResolver.query(uri, arrayOf(column), null, null, null)?.use {
        require(it.moveToFirst())
        it.getString(it.getColumnIndexOrThrow(column))
    }
    val type = contentResolver.getType(uri)
    return requireNotNull(contentResolver.openInputStream(uri)).use { read(requireNotNull(name), type, it) }
}

private class PluginStore(private val prefs: SharedPreferences) {
    private fun load() = State.entries.firstOrNull { it.name == prefs.getString(DocumentPlugin.ID, null) }
        ?: State.ABSENT

    var state by mutableStateOf(load())
        private set

    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> state = load() }

    fun set(value: State) {
        prefs.edit().putString(DocumentPlugin.ID, value.takeUnless { it == State.ABSENT }?.name).apply()
        state = value
    }

    fun checkEnabled() = check(load() == State.ENABLED)
}

@Composable
private fun rememberStore(): PluginStore {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("local_plugins", Context.MODE_PRIVATE) }
    val store = remember(prefs) { PluginStore(prefs) }
    DisposableEffect(store) {
        prefs.registerOnSharedPreferenceChangeListener(store.listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(store.listener) }
    }
    return store
}

private val State.action get() = when (this) {
    State.ABSENT -> R.string.doc_install
    State.DISABLED -> R.string.doc_enable
    State.ENABLED -> R.string.doc_disable
}

@Composable
internal fun DocumentPluginCard() {
    val context = LocalContext.current
    val store = rememberStore()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickLocal()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            failed = false
            try {
                store.set(withContext(Dispatchers.IO) {
                    context.selected(uri) { name, type, stream ->
                        require(name.endsWith(".xuyan-plugin.json", ignoreCase = true))
                        require(type in listOf(null, "application/json", "text/plain", "application/octet-stream"))
                        DocumentPlugin.install(stream)
                    }
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    CardGroup(title = { Text(stringResource(R.string.doc_title)) }) {
        formItem {
            Text(stringResource(R.string.doc_info))
            FlowRow {
                TextButton(enabled = !busy, onClick = {
                    failed = false
                    store.set(if (store.state == State.ENABLED) State.DISABLED else State.ENABLED)
                }) { Text(stringResource(store.state.action)) }
                if (store.state == State.ABSENT) {
                    TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) {
                        Text(stringResource(R.string.doc_package))
                    }
                } else {
                    TextButton(onClick = { store.set(State.ABSENT) }) { Text(stringResource(R.string.doc_remove)) }
                }
            }
            if (failed) Text(stringResource(R.string.doc_bad_package), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun DocumentImport(
    current: String,
    role: Boolean = false,
    enabled: Boolean = true,
    onDraft: (String) -> Unit,
) {
    val context = LocalContext.current
    val store = rememberStore()
    val scope = rememberCoroutineScope()
    var activate by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var source by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    var pdf by remember { mutableStateOf<PdfSelection?>(null) }
    LaunchedEffect(store.state, enabled) {
        if (store.state != State.ENABLED || !enabled) {
            reading?.cancel()
            pdf = null
            preview = null
            source = null
        }
    }
    fun readDocument(failure: Int, block: suspend () -> Unit) {
        if (reading != null || !enabled || store.state != State.ENABLED) return
        reading = scope.launch {
            error = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            } finally {
                reading = null
            }
        }
    }
    val picker = rememberLauncherForActivityResult(PickLocal()) { uri ->
        if (uri != null) readDocument(R.string.doc_invalid) {
            var selection: PdfSelection? = null
            val result = withContext(Dispatchers.IO) {
                store.checkEnabled()
                context.selected(uri) { name, type, input ->
                    try {
                        LocalDocument.read(input, name, type) { bytes, pages ->
                            selection = PdfSelection(bytes, pages, null)
                        }
                    } catch (_: NoPdfText) {
                        null
                    }
                }
            }
            store.checkEnabled()
            source = uri
            val snapshot = selection
            if (snapshot == null) preview = result
            else pdf = PdfSelection(snapshot.bytes, snapshot.pages, result)
        }
    }
    fun pick() = picker.launch(arrayOf("*/*"))
    if (reading != null) {
        TextButton(onClick = { reading?.cancel() }) {
            Text(stringResource(R.string.doc_reading) + " " + stringResource(R.string.cancel))
        }
        return
    }
    FilledTonalButton(enabled = enabled, onClick = {
        if (store.state == State.ENABLED) pick() else activate = true
    }) {
        Text(stringResource(when {
            role -> R.string.doc_role
            else -> R.string.doc_prompt
        }))
    }
    if (activate || error != null) {
        AlertDialog(
            onDismissRequest = { activate = false; error = null },
            title = { Text(stringResource(R.string.doc_title)) },
            text = { Text(stringResource(error ?: R.string.doc_info)) },
            confirmButton = {
                if (activate) TextButton(onClick = {
                    store.set(State.ENABLED)
                    activate = false
                    pick()
                }) { Text(stringResource(store.state.action)) }
            },
            dismissButton = {
                TextButton(onClick = { activate = false; error = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (store.state != State.ENABLED) return
    pdf?.let { selected ->
        PdfChoice(
            selected,
            close = { pdf = null },
            local = { preview = selected.localText; pdf = null },
            confirm = { consent, target ->
                if (pdf === selected) {
                    pdf = null
                    readDocument(R.string.doc_ocr_failed) {
                        preview = withContext(Dispatchers.IO) {
                            selected.recognize(context.cacheDir, consent, target, store::checkEnabled)
                        }
                    }
                }
            },
        )
    }
    val original = source
    val text = preview
    if (original != null && text != null) {
        DocumentPreview(original, text, role, store, { preview = it }, { preview = null }) { replace ->
            if (store.state != State.ENABLED) return@DocumentPreview
            onDraft(DocumentPlugin.applyDraft(current, text, replace))
            preview = null
        }
    }
}

@Composable
private fun PdfChoice(
    pdf: PdfSelection,
    close: () -> Unit,
    local: () -> Unit,
    confirm: (OcrConsent, OcrTransformer.Target) -> Unit,
) {
    var consent by remember(pdf) { mutableStateOf(OcrConsent()) }
    val target = remember(pdf, consent.selected) {
        if (consent.selected) OcrTransformer.documentTarget() else null
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.doc_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (pdf.localText == null) R.string.doc_scan else R.string.doc_local))
                if (pdf.eligible) {
                    OcrOption(R.string.doc_ocr, consent.selected) { consent = OcrConsent(selected = it) }
                } else {
                    Text(stringResource(R.string.doc_pages, pdf.pages))
                }
                if (consent.selected) {
                    if (target == null) {
                        Text(stringResource(R.string.doc_no_model))
                    } else {
                        val model = target.model
                        Text(
                            stringResource(
                                R.string.doc_risk,
                                pdf.pages,
                                target.provider.name,
                                listOf(model.displayName, model.modelId).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                            )
                        )
                        OcrOption(R.string.doc_ack, consent.acknowledged) {
                            consent = consent.copy(acknowledged = it)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (consent.selected && target != null) {
                FilledTonalButton(enabled = consent.acknowledged, onClick = { confirm(consent, target) }) {
                    Text(stringResource(R.string.doc_send))
                }
            } else if (!consent.selected && pdf.localText != null) {
                FilledTonalButton(onClick = local) { Text(stringResource(R.string.doc_preview)) }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun OcrOption(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(label))
    }
}

@Composable
private fun DocumentPreview(
    original: Uri,
    text: String,
    role: Boolean,
    store: PluginStore,
    edit: (String) -> Unit,
    close: () -> Unit,
    apply: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val valid = remember(text) { runCatching { LocalDocument.validate(text) }.isSuccess }
    AlertDialog(
        onDismissRequest = { if (!exporting) close() },
        title = { Text(stringResource(R.string.doc_preview)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.doc_review))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        edit(it)
                        message = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !exporting,
                    minLines = 4,
                    maxLines = 9,
                    isError = !valid,
                )
                if (!valid) Text(stringResource(R.string.doc_limit), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.doc_export), style = MaterialTheme.typography.titleSmall)
                FlowRow {
                    for ((format, mime) in listOf("txt" to "text/plain", "md" to "text/markdown", "docx" to LocalDocument.DOCX)) {
                        val save = rememberLauncherForActivityResult(CreateLocal(mime)) { target ->
                            if (target != null) scope.launch {
                                exporting = true
                                message = try {
                                    withContext(Dispatchers.IO) {
                                        store.checkEnabled()
                                        require(target.scheme == "content" && target != original)
                                        requireNotNull(context.contentResolver.openOutputStream(target, "wt")).use {
                                            LocalDocument.write(it, format, text)
                                        }
                                    }
                                    R.string.doc_done
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    R.string.doc_failed
                                } finally {
                                    exporting = false
                                }
                            }
                        }
                        TextButton(enabled = valid && !exporting, onClick = { save.launch("Xuyan.$format") }) {
                            Text(format.uppercase())
                        }
                    }
                }
                message?.let { Text(stringResource(it)) }
                FilledTonalButton(enabled = valid && !exporting, onClick = { apply(false) }) {
                    Text(stringResource(if (role) R.string.doc_add_role else R.string.doc_add_prompt))
                }
                TextButton(enabled = valid && !exporting, onClick = { confirm = true }) {
                    Text(stringResource(R.string.doc_replace))
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(enabled = !exporting, onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.doc_replace)) },
        text = { Text(stringResource(if (role) R.string.doc_confirm_role else R.string.doc_confirm_prompt)) },
        confirmButton = { TextButton(onClick = { apply(true) }) { Text(stringResource(R.string.confirm)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
