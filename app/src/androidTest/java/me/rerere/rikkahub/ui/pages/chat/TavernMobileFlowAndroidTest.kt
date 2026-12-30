package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.ui.components.richtext.RpReadableContent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Exercises real Compose/WebView and native confirmation, using synthetic local HTML only.
 * This is not a user account or signed-APK test. */
class TavernMobileFlowAndroidTest {
    @get:Rule val compose=createComposeRule()

    @Test fun nestedDisclosureInheritsOnlyBodyAction(){
        var submitted=""
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInteractiveStory provides InteractiveStory({action->
                    if(action is StAction.Draft)submitted=action.line
                    true
                })){
                    RpReadableContent("<details><summary>Open story</summary><details><summary>Nested floor</summary>choice-body</details></details>",
                        Modifier,{value,modifier->
                            if(value.trim()=="choice-body"){
                                val story=LocalInteractiveStory.current
                                TextButton(onClick={story?.submit?.invoke(StAction.Draft("nested story choice"))}){Text("Choose")}
                            }else Text(value,modifier)
                        })
                }
            }
        }
        compose.onNodeWithText("Open story").performClick()
        compose.onNodeWithText("Nested floor").performClick()
        compose.onNodeWithText("Choose").performClick()
        compose.runOnIdle{assertEquals("nested story choice",submitted)}
    }

    @Test fun twoRealBrowserDraftClicksCanConfirmWithoutResettingDOM(){
        val accepted=mutableListOf<String>()
        val plan=TavernBrowserPlanner.prepare(TavernPage("synthetic",
            """<button id='go' style='width:140px;height:48px;display:block'>Choose</button>
                <script>let count=0;document.getElementById('go').onclick=()=>triggerSlash('/setinput Route '+(++count));</script>"""),
            emptyList(),emptyList(),false,emptySet())
        val input=buildJsonObject{put("index",0);put("role","assistant");put("message","synthetic");put("name","Fixture")}
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(300.dp)){
                    TavernBrowserCard(plan,input,true,permit={true},onProposal={proposal->
                        if(proposal.draft!=null){accepted+=proposal.draft;TavernPageSubmitOutcome.SAVED}else TavernPageSubmitOutcome.REJECTED
                    })
                }
            }
        }
        try {
            compose.waitUntil(20000){
                compose.onAllNodesWithTag("tavern-browser-content").fetchSemanticsNodes().any{
                    it.config.getOrNull(SemanticsProperties.StateDescription)=="已加载"
                }
            }
        } catch (e: AssertionError) {
            throw AssertionError("Synthetic WebView readiness: " + compose.onRoot(useUnmergedTree = true).printToString(), e)
        }
        repeat(2){index->
            compose.onNodeWithTag("tavern-browser-content").performTouchInput{click(Offset(24f,18f))}
            compose.waitUntil(10000){compose.onAllNodesWithText("页面操作需要你确认").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("确认操作").performClick()
            compose.waitUntil(5000){accepted.size==index+1}
            compose.waitForIdle()
        }
        assertEquals(listOf("Route 1","Route 2"),accepted)
    }
}
