package me.rerere.rikkahub.ui.pages.extensions

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import me.rerere.rikkahub.ui.components.ui.CardGroup

/** A reactive view of the exact global gate used by runtime and outbound prompt assembly. */
@Composable
internal fun rememberTavernHelperEnabled(): Boolean {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { TavernHelperPlugin.preferences(context) }
    var enabled by remember(prefs) { mutableStateOf(TavernHelperPlugin.snapshot(context).enabled) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            enabled = TavernHelperPlugin.snapshot(context).enabled
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        enabled = TavernHelperPlugin.snapshot(context).enabled
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

@Composable
internal fun TavernHelperPluginCard() {
    val context = LocalContext.current.applicationContext
    val enabled = rememberTavernHelperEnabled()
    CardGroup(title = { Text("酒馆助手 · TavernHelper") }) {
        formItem {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (enabled) "内置 · 已加载" else "内置 · 已停用", style = MaterialTheme.typography.titleSmall)
                    Text("无需安装文件", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = enabled, onCheckedChange = { TavernHelperPlugin.setEnabled(context, it) })
            }
            Text("支持 RP 沙箱脚本中的变量、事件、消息读取及原生按钮等兼容接口。关闭后停止脚本执行、变量注入和按钮，保留已保存的脚本和状态。",
                style = MaterialTheme.typography.bodySmall)
            Text("Upstream: github.com/N0VI028/JS-Slash-Runner · github.com/MagicalAstrogy/MagVarUpdate", style = MaterialTheme.typography.bodySmall)
            Text("独立实现兼容层，不内置或复制 PolyForm Noncommercial 酒馆助手的源码与发行包。非完整浏览器扩展运行时。", style = MaterialTheme.typography.bodySmall)
            Text("外部导入脚本仍需在对应 RP 对话中单独检查、授权启用；不支持浏览器 DOM、远程模块或任意主机权限。",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
