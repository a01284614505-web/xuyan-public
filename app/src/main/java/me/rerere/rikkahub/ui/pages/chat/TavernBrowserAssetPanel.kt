package me.rerere.rikkahub.ui.pages.chat

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import me.rerere.rikkahub.data.rp.*
import java.io.ByteArrayOutputStream

internal data class TavernBrowserCatalog(val builtins: List<TavernBrowserAsset>, val imported: List<TavernBrowserAsset>, val zod: String?)

@Composable
internal fun rememberTavernBrowserCatalog(revision: Int): State<TavernBrowserCatalog?> {
    val context = LocalContext.current
    return key(revision) {
      produceState<TavernBrowserCatalog?>(null) {
        value=withContext(Dispatchers.IO) {
            try {
                TavernBrowserCatalog(TavernBrowserAssets.builtins(context),
                    TavernBrowserAssets.imported(context),runCatching{TavernZodLibrary.browserScript()}.getOrNull())
            }catch(e:CancellationException){throw e}
            catch(_:Exception){TavernBrowserCatalog(emptyList(),emptyList(),null)}
        }
      }
    }
}

/** SAF selection remains a native user action. Imported script bytes are reviewed data
 * and never executed by the import path. */
@Composable
internal fun TavernBrowserAssetPanel(
    imported: List<TavernBrowserAsset>,
    extra: Set<String>, onExtra: (Set<String>)->Unit,
    onChanged: ()->Unit,
) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var expanded by remember{mutableStateOf(false)}
    var bytes by remember{mutableStateOf<ByteArray?>(null)}
    var name by remember{mutableStateOf("")}
    var alias by remember{mutableStateOf("")}
    var license by remember{mutableStateOf("")}
    var kind by remember{mutableStateOf(TavernAssetKind.CLASSIC)}
    var agreed by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var page by remember{mutableIntStateOf(0)}
    var inspect by remember{mutableStateOf(false)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri->
        if(uri!=null&&!busy){
            busy=true;problem=null;bytes=null;agreed=false;inspect=false;page=0
            scope.launch {
                try{
                    val (filename,data)=withContext(Dispatchers.IO){
                        val resolved=context.contentResolver
                        val display=resolved.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{c->
                            if(c.moveToFirst())c.getString(0) else null
                        }?.take(160)?.ifBlank{"依赖.js"}?:"依赖.js"
                        val input=resolved.openInputStream(uri)?:error("无法读取所选文件")
                        val output=ByteArrayOutputStream()
                        input.use{stream->
                            val buffer=ByteArray(16*1024);var total=0
                            while(true){val count=stream.read(buffer);if(count<0)break;total+=count;require(total<=3_000_000){"依赖超过 3 MB"};output.write(buffer,0,count)}
                        }
                        display to output.toByteArray()
                    }
                    name=filename;alias="./"+filename.filter{it.isLetterOrDigit()||it in "._-"}.ifBlank{"asset.js"}
                    kind=when{filename.endsWith(".mjs",true)->TavernAssetKind.MODULE;filename.endsWith(".css",true)->TavernAssetKind.CSS;else->TavernAssetKind.CLASSIC}
                    license="";bytes=data
                }catch(e:CancellationException){throw e}catch(e:Exception){problem=e.message.orEmpty().take(140)}
                finally{busy=false}
            }
        }
    }
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起本地依赖" else "管理离线依赖")}
    if(!expanded)return
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text("运行时绝不下载 CDN。可选择你有权使用的 JS、ESM、CSS 或明确的脚本导出 JSON；登记精确 URL/模块名，保存后供后续楼层复用。")
        imported.take(16).forEach{asset->
            val key=asset.aliases.single()
            Row(Modifier.fillMaxWidth()){
                Checkbox(key in extra,onCheckedChange={checked->onExtra(if(checked) extra+key else extra-key)})
                Column(Modifier.weight(1f)){
                    Text(asset.label,style=MaterialTheme.typography.bodySmall)
                    Text(key,style=MaterialTheme.typography.labelSmall)
                }
                TextButton(enabled=!busy,onClick={
                    busy=true
                    scope.launch{
                        try{withContext(Dispatchers.IO){TavernBrowserAssets.remove(context,key)};onExtra(extra-key);onChanged()}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){problem=e.message.orEmpty().take(140)}
                        finally{busy=false}
                    }
                }){Text("移除")}
            }
        }
        Text("勾选的额外依赖允许本页面动态导入；已在页面声明的精确依赖会自动列入下一次审核。",style=MaterialTheme.typography.labelSmall)
        TextButton(enabled=!busy,onClick={launcher.launch(arrayOf("application/javascript","text/javascript","application/json","text/css","text/plain","application/octet-stream"))}){Text("选择本地依赖文件")}
        val selected=bytes
        if(selected!=null){
            val source=remember(selected,name,kind){runCatching{TavernBrowserAssets.decode(selected,name,kind)}}
            Text(name,style=MaterialTheme.typography.titleSmall)
            OutlinedTextField(alias,{alias=it;agreed=false},label={Text("精确 URL / 模块名 / ./相对路径")},modifier=Modifier.fillMaxWidth(),singleLine=true)
            Row{
                TavernAssetKind.entries.forEach{candidate->TextButton(onClick={kind=candidate;agreed=false;page=0}){
                    Text(if(kind==candidate)"✓ ${candidate.name}" else candidate.name)
                }}
            }
            OutlinedTextField(license,{license=it;agreed=false},label={Text("许可证或授权来源（必填）")},modifier=Modifier.fillMaxWidth(),singleLine=true)
            source.exceptionOrNull()?.let{Text(it.message.orEmpty(),color=MaterialTheme.colorScheme.error)}
            source.getOrNull()?.let{code->
                Text("SHA256：${browserSha(code.encodeToByteArray())}",style=MaterialTheme.typography.labelSmall)
                TextButton(onClick={inspect=!inspect}){Text(if(inspect)"收起源码" else "查看来源源码")}
                if(inspect){
                    val n=cardContentPageCount(code)
                    Row{
                        TextButton(enabled=page>0,onClick={page--}){Text("上一段")}
                        Text("${page+1}/$n")
                        TextButton(enabled=page+1<n,onClick={page++}){Text("下一段")}
                    }
                    Text(cardContentPage(code,page),style=MaterialTheme.typography.bodySmall)
                }
                Row{Checkbox(agreed,{agreed=it});Text("我确认有权使用此源码，并审核其作为离线依赖供后续页面选用")}
                Button(enabled=agreed&&!busy&&TavernBrowserAssets.validAlias(alias)&&license.isNotBlank(),onClick={
                    busy=true;problem=null
                    scope.launch{
                        try{
                            val a=alias;val n=name;val l=license;val k=kind
                            withContext(Dispatchers.IO){TavernBrowserAssets.save(context,a,n,l,k,code)}
                            onChanged();bytes=null;agreed=false
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){problem=e.message.orEmpty().take(140)}
                        finally{busy=false}
                    }
                }){Text("审核并保存依赖")}
            }
            TextButton(onClick={bytes=null},enabled=!busy){Text("取消")}
        }
        problem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }
}
