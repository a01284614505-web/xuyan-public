package me.rerere.rikkahub.ui.pages.setting

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.ChatFontFamily
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.rememberAmoledDarkMode
import me.rerere.rikkahub.ui.hooks.rememberColorMode
import me.rerere.rikkahub.ui.theme.ReadingTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.rikkahub.ui.theme.selectLayout
import me.rerere.rikkahub.ui.theme.paletteFor
import me.rerere.rikkahub.ui.theme.readingBodyStyle
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.theme.MIN_BLUR_SDK
import me.rerere.rikkahub.ui.theme.LocalReadingTheme
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer
import me.rerere.rikkahub.ui.theme.readingPageTopBarColors
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingPreferencesThemePage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var amoledDarkMode by rememberAmoledDarkMode()
    var colorMode by rememberColorMode()
    val display = settings.displaySetting
    val reading = LocalReadingTheme.current
    val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val paletteId = settings.paletteFor()
    val bodyFont = rememberChatFontFamily(display)
    var showFontSheet by rememberSaveable { mutableStateOf(false) }

    fun updateDisplay(transform: (DisplaySetting) -> DisplaySetting) {
        vm.updateSettings { latest -> latest.copy(displaySetting = transform(latest.displaySetting)) }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navController = LocalNavController.current

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text("外观", style = readingTitleStyle(MaterialTheme.typography.headlineMedium))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = readingPageTopBarColors()
            )
        },
        modifier = Modifier.readingBackdrop().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = readingPageContainer()
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item("presets") {
                CardGroup {
                    formItem(headlineContent = { Text("界面样式") }) {
                        ConnectedChoiceButtons(
                            options = listOf(ReadingTheme.STANDARD, ReadingTheme.BOOK, ReadingTheme.GLASS),
                            selected = reading,
                            onSelect = { layout ->
                                vm.updateSettings { it.selectLayout(layout) }
                            },
                        ) { layout, selected ->
                            val label = when (layout) {
                                ReadingTheme.BOOK -> "书页"
                                ReadingTheme.GLASS -> "玻璃"
                                ReadingTheme.STANDARD -> "续言原版"
                            }
                            ConnectedChoiceLabel(text = label, selected = selected)
                        }
                    }
                    item(
                        onClick = { navController.navigate(Screen.SettingTheme) },
                        headlineContent = { Text("全局配色") },
                        supportingContent = {
                            val preset = PresetThemes.firstOrNull { it.id == paletteId }
                            when {
                                settings.dynamicColor && dynamicAvailable -> Text("跟随系统动态色")
                                preset != null -> preset.name()
                                else -> Text(settings.customThemes.firstOrNull { it.id == paletteId }?.name.orEmpty())
                            }
                        },
                        trailingContent = { Icon(HugeIcons.ArrowRight01, contentDescription = null) },
                    )
                    formItem(headlineContent = { Text("明暗外观") }) {
                        ConnectedChoiceButtons(
                            options = ColorMode.entries,
                            selected = colorMode,
                            onSelect = { selected -> colorMode = selected },
                        ) { mode, selected -> ConnectedChoiceLabel(
                            text = when (mode) {
                                ColorMode.SYSTEM -> "跟随系统"
                                ColorMode.LIGHT -> "浅色"
                                ColorMode.DARK -> "深色"
                            },
                            selected = selected,
                        ) }
                    }
                }
            }
            item("preview") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (reading.glass) 0.72f else 1f),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("正文预览", style = readingTitleStyle(MaterialTheme.typography.titleMediumEmphasized))
                        Text(
                            text = "文字可以像书页一样舒展。\nThe art of conversation.",
                            style = readingBodyStyle(bodyFont, display.fontSizeRatio),
                        )
                    }
                }
            }
            item("readingControls") {
                CardGroup {
                    item(
                        onClick = { navController.navigate(Screen.AssistantBasic(settings.assistantId.toString())) },
                        headlineContent = { Text(stringResource(R.string.assistant_page_chat_background)) },
                        trailingContent = { Icon(HugeIcons.ArrowRight01, null) },
                    )
                    formItem(headlineContent = { Text("消息样式") }) {
                        ConnectedChoiceButtons(
                            options = listOf(null, false, true),
                            selected = display.showAssistantBubble,
                            onSelect = { bubble -> updateDisplay { it.copy(showAssistantBubble = bubble) } },
                        ) { bubble, selected ->
                            val label = when (bubble) {
                                null -> "跟随主题"
                                false -> "正文"
                                true -> "气泡"
                            }
                            ConnectedChoiceLabel(text = label, selected = selected)
                        }
                    }
                    item(
                        onClick = { showFontSheet = true },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_chat_font_family_title)) },
                        trailingContent = { Icon(HugeIcons.ArrowRight01, null) },
                    )
                    if (reading.glass) {
                        switchItem(
                            checked = Build.VERSION.SDK_INT < MIN_BLUR_SDK || display.reduceGlassEffects,
                            enabled = Build.VERSION.SDK_INT >= MIN_BLUR_SDK,
                            onCheckedChange = { checked ->
                                updateDisplay { it.copy(reduceGlassEffects = checked) }
                            },
                            headlineContent = { Text("减少玻璃效果") },
                            supportingContent = { if (Build.VERSION.SDK_INT < MIN_BLUR_SDK) Text("此设备已使用实色降级。") },
                        )
                    }
                }
            }
            item {
                CardGroup {
                    switchItem(
                        checked = settings.dynamicColor,
                        onCheckedChange = { enabled ->
                            vm.updateSettings { latest ->
                                latest.selectLayout(reading).copy(dynamicColor = enabled)
                            }
                        },
                        supportingContent = { Text(stringResource(R.string.setting_page_dynamic_color_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_dynamic_color)) },
                    )
                    switchItem(
                        checked = amoledDarkMode,
                        onCheckedChange = { amoledDarkMode = it },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_amoled_dark_mode_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_amoled_dark_mode_title)) },
                    )
                }
            }
        }
    }

    if (showFontSheet) {
        ReadingFontSheet(
            display = display,
            onSelectFont = { font -> updateDisplay { it.copy(chatFontFamily = font) } },
            onSelectScale = { ratio -> updateDisplay { it.copy(fontSizeRatio = ratio) } },
            onAdvanced = {
                showFontSheet = false
                navController.navigate(Screen.SettingPreferencesUI) { launchSingleTop = true }
            },
            onDismiss = { showFontSheet = false },
        )
    }
}

@Composable
private fun ReadingFontSheet(
    display: DisplaySetting,
    onSelectFont: (ChatFontFamily) -> Unit,
    onSelectScale: (Float) -> Unit,
    onAdvanced: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val font = rememberChatFontFamily(display)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.setting_display_page_chat_font_family_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "我们在不同的时刻重新理解过去。\nThe past is never quite finished.",
                style = readingBodyStyle(font, display.fontSizeRatio),
            )
            ConnectedChoiceButtons(
                options = listOf(ChatFontFamily.SERIF, ChatFontFamily.DEFAULT),
                selected = display.chatFontFamily,
                onSelect = onSelectFont,
            ) { family, selected ->
                ConnectedChoiceLabel(text = if (family == ChatFontFamily.SERIF) "衬线正文" else "无衬线正文", selected = selected)
            }
            ConnectedChoiceButtons(
                options = listOf(0.9f, 1f, 1.15f),
                selected = display.fontSizeRatio,
                onSelect = onSelectScale,
            ) { ratio, selected ->
                val label = when (ratio) {
                    0.9f -> "小"
                    1f -> "标准"
                    else -> "大"
                }
                ConnectedChoiceLabel(text = label, selected = selected)
            }
            CardGroup {
                item(
                    onClick = onAdvanced,
                    headlineContent = { Text("完整排版设置") },
                    trailingContent = { Icon(HugeIcons.ArrowRight01, null) },
                )
            }
        }
    }
}
