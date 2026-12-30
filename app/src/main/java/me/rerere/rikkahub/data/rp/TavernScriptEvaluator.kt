package me.rerere.rikkahub.data.rp

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Async local-only evaluator. No Kotlin functions, tools, filesystem or network are bound.
 *  QuickJS native deadline/heap caps cover both source and serialization; unresolved promises fail. */
internal suspend fun evaluateTavernScript(code: String, timeoutMillis: Long): String = withContext(Dispatchers.Default) {
    fun failure(message: String) = buildJsonObject { put("error", message.take(300)) }.toString()
    try {
        withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
            quickJs(Dispatchers.Default) {
                memoryLimit = 48L * 1024 * 1024
                maxStackSize = 384L * 1024
                evaluationTimeoutMillis = timeoutMillis.coerceAtLeast(1L)
                val wrapper = """
                    (() => {
                      const stringify=JSON.stringify, toString=String;
                      let result='';
                      Object.defineProperty(globalThis,'__xuyanTavernCompletion',{value:()=>result});
                      const quiet=()=>{};
                      Object.defineProperty(globalThis,'console',{value:Object.freeze({log:quiet,info:quiet,warn:quiet,error:quiet,debug:quiet}),configurable:false,writable:false});
                      const finish=v=>{try { const body=stringify(v); if(body.length>1048576)throw Error('Script result too large');result=stringify({result:body}); }
                        catch(e){result=stringify({error:toString(e).slice(0,300)});}};
                      const fail=e=>{result=stringify({error:toString(e).slice(0,300)});};
                      try { Promise.resolve((0,eval)(${JsonPrimitive(code)})).then(finish,fail); } catch(e){fail(e);}
                      return 'started';
                    })()
                """.trimIndent()
                evaluate<String>(wrapper)
                // Native QuickJS drains pending microtasks on evaluate. No timers or host callbacks
                // can wake a pending promise, so bounded polling never holds a hidden task forever.
                var result = ""
                repeat(4) {
                    currentCoroutineContext().ensureActive()
                    if (result.isEmpty()) result = evaluate<String>("__xuyanTavernCompletion()")
                }
                if (result.isEmpty()) failure("Script promise did not settle") else result
            }
        } ?: failure("Script deadline exceeded")
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { failure(e.message ?: "Script evaluation failed") }
}
