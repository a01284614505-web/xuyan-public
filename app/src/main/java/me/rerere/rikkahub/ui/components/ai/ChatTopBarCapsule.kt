package me.rerere.rikkahub.ui.components.ai

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.theme.MIN_BLUR_SDK
import me.rerere.rikkahub.ui.theme.LocalReadingTheme
import me.rerere.rikkahub.ui.theme.ReadingTheme

// 顶部栏按钮的浮动胶囊容器，背景效果与底部输入框保持一致；
// 背景单独一层，按 [showBackground] 淡入淡出，按钮本身始终显示
@Composable
fun ChatTopBarCapsule(
    hazeState: HazeState,
    displaySetting: DisplaySetting,
    showBackground: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val glass = LocalReadingTheme.current.glass
    val effective = ReadingTheme.STANDARD.inputEffect(displaySetting)
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = if (glass && effective.enableBlurEffect) 0.78f else 1f)
    val animatedAlpha by animateFloatAsState(
        targetValue = if (showBackground || glass) 1f else 0f,
        label = "ChatTopBarCapsuleBackground",
    )
    val backgroundAlpha = if (Build.VERSION.SDK_INT < MIN_BLUR_SDK || !effective.enableBlurEffect) {
        if (showBackground || glass) 1f else 0f
    } else animatedAlpha
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (backgroundAlpha > 0f) {
            Surface(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = backgroundAlpha }
                    .clip(CircleShape)
                    .chatInputHaze(
                        hazeState = hazeState,
                        displaySetting = effective,
                        containerColor = containerColor,
                        shape = CircleShape,
                    ),
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (effective.enableBlurEffect) 0.5f else 1f)),
                color = if (effective.enableBlurEffect) Color.Transparent else containerColor.copy(alpha = 1f),
                content = {},
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
