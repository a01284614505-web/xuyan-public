package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.WallpaperContrast
import me.rerere.rikkahub.data.model.resolveWallpaperContrast
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.LocalExtendColors
import me.rerere.rikkahub.ui.theme.darkExtendColors
import me.rerere.rikkahub.ui.theme.lightExtendColors
import me.rerere.rikkahub.ui.theme.presets.BlackThemePreset
import me.rerere.rikkahub.ui.theme.presets.ClaudeThemePreset
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.utils.getActivity

private val LocalWallpaperContrast = staticCompositionLocalOf<WallpaperContrast?> { null }

/** The wallpaper's contrast is isolated to this chat, not the global theme or other assistants. */
@Composable
internal fun AssistantWallpaperTheme(assistant: Assistant, content: @Composable () -> Unit) {
    val source = assistant.background?.takeUnless { it.isBlank() || assistant.useGradientBackground }
    if (source == null) {
        content()
        return
    }
    val context = LocalContext.current
    val fallbackDark = LocalDarkMode.current
    var pixels by remember(source) { mutableStateOf<IntArray?>(null) }
    // A bounded software thumbnail is safe on old Android devices; no full-resolution
    // bitmap is copied and decoding failure simply uses the contrast-protected fallback.
    LaunchedEffect(source, context) {
        pixels = try {
            val request = ImageRequest.Builder(context)
                .data(source)
                .size(64, 64)
                .allowHardware(false)
                .build()
            val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
            val bitmap = (image as? BitmapImage)?.bitmap
            withContext(Dispatchers.Default) {
                bitmap?.takeIf { it.width > 0 && it.height > 0 }?.let { sample ->
                    val width = minOf(sample.width, 64)
                    val height = minOf(sample.height, 64)
                    IntArray(width * height) { index ->
                        sample.getPixel(
                            (index % width) * sample.width / width,
                            (index / width) * sample.height / height,
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val appearance = remember(pixels, assistant.backgroundTextMode, assistant.backgroundOpacity, fallbackDark) {
        resolveWallpaperContrast(assistant.backgroundTextMode, pixels, assistant.backgroundOpacity, fallbackDark)
    }
    val foreground = if (appearance.dark) Color.White else Color.Black
    val base = if (appearance.dark) Color.Black else Color.White
    val scheme = remember(appearance.dark) {
        val original = if (appearance.dark) ClaudeThemePreset.standardDark else BlackThemePreset.standardLight
        original.copy(
            background = base,
            onBackground = foreground,
            onSurface = foreground,
            onSurfaceVariant = foreground,
            primary = if (appearance.dark) Color(0xFFF2F2F7) else Color(0xFF252525),
            onPrimary = base,
        )
    }
    val view = LocalView.current
    val activity = view.context.getActivity()
    if (!view.isInEditMode && activity != null) {
        DisposableEffect(view, activity, appearance.dark) {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            val oldStatus = controller.isAppearanceLightStatusBars
            val oldNav = controller.isAppearanceLightNavigationBars
            controller.isAppearanceLightStatusBars = !appearance.dark
            controller.isAppearanceLightNavigationBars = !appearance.dark
            onDispose {
                controller.isAppearanceLightStatusBars = oldStatus
                controller.isAppearanceLightNavigationBars = oldNav
            }
        }
    }
    CompositionLocalProvider(
        LocalWallpaperContrast provides appearance,
        LocalDarkMode provides appearance.dark,
        LocalExtendColors provides remember(appearance.dark) {
            if (appearance.dark) darkExtendColors() else lightExtendColors()
        },
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
            motionScheme = MaterialTheme.motionScheme,
            content = content,
        )
    }
}

@Composable
fun AssistantBackground(assistant: Assistant, modifier: Modifier) {
    if (assistant.useGradientBackground) {
        MeshGradientBackground(modifier = modifier)
        return
    }
    if (!assistant.background.isNullOrBlank()) {
        val appearance = LocalWallpaperContrast.current
        val maskColor = if (appearance?.dark ?: LocalDarkMode.current) Color.Black else Color.White
        val backgroundOpacity = assistant.backgroundOpacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        Box(modifier = modifier.fillMaxSize().background(maskColor)) {
            AsyncImage(
                model = assistant.background,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(backgroundOpacity),
            )
            // The dark/light mask agrees with the selected text colour, not the global theme.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(maskColor.copy(alpha = appearance?.scrimOpacity ?: 0.56f))
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize().readingBackdrop())
    }
}
