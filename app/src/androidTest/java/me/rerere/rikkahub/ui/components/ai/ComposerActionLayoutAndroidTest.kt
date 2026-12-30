package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual Compose measurement of the production slot layout; not a full app/IME test. */
class ComposerActionLayoutAndroidTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editorGetsWholeRowAndActionsStayBelowWhenExpanded() {
        val inline = mutableStateOf(true)
        val tall = mutableStateOf(false)
        compose.setContent {
            Box(Modifier.width(280.dp)) {
                ComposerActionLayout(
                    inline = inline.value,
                    editor = { Box(Modifier.fillMaxWidth().height(if (tall.value) 108.dp else 56.dp).testTag("editor")) },
                    leading = { Box(Modifier.size(48.dp).testTag("plus")) },
                    trailing = { Box(Modifier.size(48.dp).testTag("send")) },
                )
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val strip = bounds("editor")
        assertTrue(bounds("plus").right <= strip.left + 1f)
        assertTrue(strip.right <= bounds("send").left + 1f)
        compose.runOnIdle { inline.value = false; tall.value = true }
        val expanded = bounds("editor")
        assertTrue(expanded.width > strip.width)
        assertTrue(bounds("plus").top >= expanded.bottom - 1f)
        assertTrue(bounds("send").top >= expanded.bottom - 1f)
        assertEquals(bounds("plus").left, expanded.left, 1f)
        assertEquals(bounds("send").right, expanded.right, 1f)
        compose.runOnIdle { tall.value = false; inline.value = true }
        assertEquals(strip.width, bounds("editor").width, 1f)
    }
}
