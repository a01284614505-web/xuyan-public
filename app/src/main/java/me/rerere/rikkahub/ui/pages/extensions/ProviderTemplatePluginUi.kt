package me.rerere.rikkahub.ui.pages.extensions

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.plugin.ProviderTemplatePlugin
import me.rerere.rikkahub.ui.components.ui.CardGroup
import org.koin.compose.koinInject

@Composable
internal fun ProviderTemplatePluginCard() {
    val context = LocalContext.current
    val settingsStore = koinInject<SettingsStore>()
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<ProviderTemplatePlugin.Draft?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                draft = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { ProviderTemplatePlugin.parse(it) }
                        ?: error("无法打开模板")
                }
                result = ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { result = e.message ?: "模板解析失败" }
            finally { busy = false }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(ProviderTemplatePlugin.EXAMPLE.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入模板")
                }
                result = "示例已导出"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { result = e.message ?: "导出失败" }
        }
    }
    CardGroup(title = { Text("服务商模板 · OpenAI 兼容") }) {
        formItem {
            Text("导入声明式模板以新增自定义服务商、聊天/生图/嵌入模型和请求参数。模板不执行代码、不读取密钥、不连接网络。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("application/json", "text/*")) }) { Text("导入模板") }
                TextButton(enabled = !busy, onClick = { exporter.launch("provider.xuyan-plugin.json") }) { Text("导出示例") }
            }
            if (result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall)
        }
    }
    draft?.let { reviewed ->
        val provider = reviewed.provider
        AlertDialog(
            onDismissRequest = { if (!busy) draft = null },
            title = { Text("确认新增服务商") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(provider.name)
                    Text(provider.baseUrl)
                    Text("生图：${provider.imageGenerationsPath}")
                    Text("模型与模板参数：")
                    provider.models.forEach { model ->
                        Text("${model.displayName} · ${model.modelId} · ${model.type}")
                        if (model.customBodies.isNotEmpty()) Text(model.customBodies.joinToString { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("确认后只新增禁用的服务商，不覆盖现有配置。请在服务商设置核对地址、自行填写密钥并启用。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        settingsStore.update { latest -> latest.copy(providers = reviewed.appendTo(latest.providers)) }
                        draft = null
                        result = "已新增；请到服务商设置启用"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { result = e.message ?: "新增失败" }
                    finally { busy = false }
                }
            }) { Text("确认新增") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { draft = null }) { Text("取消") } },
        )
    }
}
