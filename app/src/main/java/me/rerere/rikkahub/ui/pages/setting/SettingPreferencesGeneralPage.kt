package me.rerere.rikkahub.ui.pages.setting

import android.os.Build
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.TextButton
import me.rerere.ui.components.OutlinedNumberInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.AUTO_COMPRESS_THRESHOLD_RANGE
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.LocalReadingTheme
import me.rerere.rikkahub.ui.theme.availableBackgroundEffects
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingPreferencesGeneralPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var displaySetting by remember(settings) { mutableStateOf(settings.displaySetting) }
    var ttsPlaybackSpeed by remember(settings.defaultTTSPlaybackSpeed) {
        mutableFloatStateOf(settings.defaultTTSPlaybackSpeed)
    }

    fun updateDisplaySetting(setting: DisplaySetting) {
        displaySetting = setting
        vm.updateSettings { it.copy(displaySetting = setting) }
    }

    val reading = LocalReadingTheme.current
    val supportedEffects = availableBackgroundEffects(Build.VERSION.SDK_INT)
    val effect = reading.inputEffect(displaySetting)
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.setting_page_preferences_general))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                CardGroup(title = { Text(stringResource(R.string.request_budget_title)) }) {
                    formItem {
                        Text(stringResource(R.string.request_budget_limit))
                        OutlinedNumberInput(
                            value = settings.networkSetting.maxEstimatedInputTokens,
                            onValueChange = { value ->
                                vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(
                                    maxEstimatedInputTokens = value.coerceAtLeast(0))) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(16_000, 32_000, 128_000).forEach { value ->
                                TextButton(onClick = { vm.updateSettings {
                                    it.copy(networkSetting = it.networkSetting.copy(maxEstimatedInputTokens = value))
                                }}) { Text("${value / 1000}K") }
                            }
                        }
                        Text(stringResource(R.string.request_budget_explanation))
                        TextButton(onClick = { vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(maxEstimatedInputTokens = 0)) } }) { Text("关闭预算提醒") }
                    }
                    switchItem(
                        checked = settings.networkSetting.budgetStrictApproval,
                        onCheckedChange = { enabled -> vm.updateSettings {
                            it.copy(networkSetting = it.networkSetting.copy(budgetStrictApproval = enabled))
                        } },
                        headlineContent = { Text(stringResource(R.string.request_budget_strict_title)) },
                        supportingContent = { Text(stringResource(R.string.request_budget_strict_description)) },
                    )
                    switchItem(checked = settings.networkSetting.budgetApprovalTimeoutSeconds > 0, onCheckedChange = { enabled -> vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(budgetApprovalTimeoutSeconds = if (enabled) 120 else 0)) } }, headlineContent = { Text("预算审批自动过期") }, supportingContent = { Text("关闭后保持等待；切换对话或暂离应用不会取消，停止任务或删除会话仍取消。") })
                    formItem {
                        if (settings.networkSetting.budgetApprovalTimeoutSeconds > 0) OutlinedNumberInput(value = settings.networkSetting.budgetApprovalTimeoutSeconds, onValueChange = { value -> vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(budgetApprovalTimeoutSeconds = value.coerceIn(1, 3600))) } }, modifier = Modifier.fillMaxWidth())
                    }
                    formItem {
                        Text(stringResource(R.string.request_budget_search_count))
                        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(3, 5, 10).forEach { count ->
                                val chosen = settings.networkSetting.searchContextResultCount == count && settings.searchCommonOptions.resultSize == count
                                FilledTonalButton(
                                    enabled = !chosen,
                                    onClick = {
                                        vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(
                                            searchContextResultCount = count),
                                            searchCommonOptions = it.searchCommonOptions.copy(resultSize = count)) }
                                    },
                                ) { Text(count.toString()) }
                            }
                        }
                        Text(stringResource(R.string.request_budget_search_characters))
                        OutlinedNumberInput(
                            value = settings.networkSetting.initialSearchCharacters,
                            onValueChange = { value -> vm.updateSettings { it.copy(networkSetting =
                                it.networkSetting.copy(initialSearchCharacters = value.coerceIn(100, 10_000))) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1000, 3000).forEach { value ->
                                TextButton(onClick = { vm.updateSettings { it.copy(networkSetting =
                                    it.networkSetting.copy(initialSearchCharacters = value)) } }) { Text(value.toString()) }
                            }
                        }
                        Text(stringResource(R.string.request_budget_search_explanation))
                    }
                }
            }
            item {
                var createNewConversationOnStart by rememberSharedPreferenceBoolean(
                    "create_new_conversation_on_start",
                    true
                )
                CardGroup {
                    switchItem(
                        checked = createNewConversationOnStart,
                        onCheckedChange = { createNewConversationOnStart = it },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_create_new_conversation_on_start_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_create_new_conversation_on_start_title)) },
                    )
                    switchItem(
                        checked = displaySetting.sendOnEnter,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(sendOnEnter = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_send_on_enter_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_send_on_enter_title)) },
                    )
                }
            }

            item {
                var deliveryAssistantId by remember(settings.assistantId) { mutableStateOf(settings.assistantId) }
                var chooseDeliveryAssistant by remember { mutableStateOf(false) }
                val deliveryAssistant = settings.assistants.firstOrNull { it.id == deliveryAssistantId }
                    ?: settings.assistants.firstOrNull { it.id == settings.assistantId }
                if (deliveryAssistant != null) CardGroup(title = { Text("消息发送方式") }) {
                    formItem {
                        Box {
                            TextButton(onClick = { chooseDeliveryAssistant = true }) {
                                Text("助手：" + deliveryAssistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) })
                            }
                            DropdownMenu(expanded = chooseDeliveryAssistant, onDismissRequest = { chooseDeliveryAssistant = false }) {
                                settings.assistants.forEach { option ->
                                    DropdownMenuItem(text = { Text(option.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }) },
                                        onClick = { deliveryAssistantId = option.id; chooseDeliveryAssistant = false })
                                }
                            }
                        }
                    }
                    switchItem(
                        checked = deliveryAssistant.messageDelivery.realtime,
                        onCheckedChange = { enabled -> vm.updateSettings { latest ->
                            latest.copy(assistants = latest.assistants.map { assistant ->
                                if (assistant.id == deliveryAssistant.id) assistant.copy(messageDelivery = assistant.messageDelivery.copy(realtime = enabled)) else assistant
                            })
                        } },
                        headlineContent = { Text(stringResource(if (deliveryAssistant.messageDelivery.realtime) R.string.chat_delivery_realtime else R.string.chat_delivery_queue)) },
                        supportingContent = { Text("仅作用于所选助手；关闭时排队。RP 未授权或模型不支持实时插话时仍按排队处理。") },
                    )
                }
            }

            item {
                SubagentSettingsCard(settings.networkSetting.subagents, settings) { value ->
                    vm.updateSettings { it.copy(networkSetting = it.networkSetting.copy(subagents = value)) }
                }
            }

            item { ToolArchiveSettingsCard() }

            item {
                CardGroup {
                    switchItem(
                        checked = settings.enableAutoCompress,
                        onCheckedChange = {
                            vm.updateSettings { latest -> latest.copy(enableAutoCompress = it) }
                        },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_auto_compress_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_auto_compress_title)) },
                    )
                    if (settings.enableAutoCompress) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_auto_compress_threshold_title)) },
                            supportingContent = { Text(stringResource(R.string.setting_display_page_auto_compress_threshold_desc)) },
                            trailingContent = {
                                CardGroupValue("${(settings.autoCompressThreshold * 100).roundToInt()}%")
                            },
                        ) {
                            Slider(
                                value = settings.autoCompressThreshold,
                                onValueChange = {
                                    // 按 5% 取整，避免浮点误差存成 0.79999995 之类的值
                                    val value = (it * 20).roundToInt() / 20f
                                    vm.updateSettings { latest -> latest.copy(autoCompressThreshold = value) }
                                },
                                valueRange = AUTO_COMPRESS_THRESHOLD_RANGE,
                                steps = 8,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.showMessageJumper,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(showMessageJumper = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_show_message_jumper_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_show_message_jumper_title)) },
                    )
                    if (displaySetting.showMessageJumper) {
                        switchItem(
                            checked = displaySetting.messageJumperOnLeft,
                            onCheckedChange = { updateDisplaySetting(displaySetting.copy(messageJumperOnLeft = it)) },
                            supportingContent = { Text(stringResource(R.string.setting_display_page_message_jumper_position_desc)) },
                            headlineContent = { Text(stringResource(R.string.setting_display_page_message_jumper_position_title)) },
                        )
                    }
                    switchItem(
                        checked = displaySetting.enableAutoScroll,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(enableAutoScroll = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_enable_auto_scroll_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_enable_auto_scroll_title)) },
                    )
                    if (displaySetting.enableAutoScroll) {
                        switchItem(
                            checked = displaySetting.followReplyAfterSend,
                            onCheckedChange = { updateDisplaySetting(displaySetting.copy(followReplyAfterSend = it)) },
                            headlineContent = { Text(stringResource(R.string.setting_display_page_follow_reply)) },
                            supportingContent = { Text(stringResource(R.string.setting_display_page_follow_reply_desc)) },
                        )
                    }
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = effect.enableBlurEffect,
                        enabled = supportedEffects.isNotEmpty(),
                        onCheckedChange = { updateDisplaySetting(reading.withInputEffectEnabled(displaySetting, it)) },
                        supportingContent = {
                            Text(when {
                                supportedEffects.isEmpty() -> "Android 12 以下使用稳定实色，不启用模糊。"
                                supportedEffects.size == 1 -> "Android 12/12L 支持普通模糊，折射玻璃需 Android 13 及以上。"
                                else -> stringResource(R.string.setting_display_page_background_effect_desc)
                            })
                        },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_background_effect_title)) },
                    )
                    if (effect.enableBlurEffect && supportedEffects.size > 1) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_background_effect_type)) },
                        ) {
                            ConnectedChoiceButtons(
                                options = supportedEffects,
                                selected = effect.backgroundEffectType,
                                onSelect = { updateDisplaySetting(reading.withInputEffectType(displaySetting, it)) },
                            ) { type, selected ->
                                ConnectedChoiceLabel(
                                    text = when (type) {
                                        BackgroundEffectType.BLUR -> stringResource(R.string.setting_display_page_background_effect_blur)
                                        BackgroundEffectType.GLASS -> stringResource(R.string.setting_display_page_background_effect_glass)
                                    },
                                    selected = selected,
                                )
                            }
                        }
                    }
                    switchItem(
                        checked = displaySetting.enableMessageGenerationHapticEffect,
                        onCheckedChange = {
                            updateDisplaySetting(displaySetting.copy(enableMessageGenerationHapticEffect = it))
                        },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_enable_message_generation_haptic_effect_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_enable_message_generation_haptic_effect_title)) },
                    )
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.skipCropImage,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(skipCropImage = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_skip_crop_image_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_skip_crop_image_title)) },
                    )
                    switchItem(
                        checked = displaySetting.pasteLongTextAsFile,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(pasteLongTextAsFile = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_as_file_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_as_file_title)) },
                    )
                    if (displaySetting.pasteLongTextAsFile) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_paste_long_text_threshold_title)) },
                            trailingContent = { CardGroupValue("${displaySetting.pasteLongTextThreshold}") },
                        ) {
                            Slider(
                                value = displaySetting.pasteLongTextThreshold.toFloat(),
                                onValueChange = {
                                    updateDisplaySetting(displaySetting.copy(pasteLongTextThreshold = it.toInt()))
                                },
                                valueRange = 100f..10000f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = displaySetting.enableVolumeKeyScroll,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(enableVolumeKeyScroll = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_title)) },
                    )
                    if (displaySetting.enableVolumeKeyScroll) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_display_page_volume_key_scroll_ratio)) },
                            trailingContent = { CardGroupValue("${(displaySetting.volumeKeyScrollRatio * 100).toInt()}%") },
                        ) {
                            Slider(
                                value = displaySetting.volumeKeyScrollRatio,
                                onValueChange = {
                                    updateDisplaySetting(displaySetting.copy(volumeKeyScrollRatio = it))
                                },
                                valueRange = 0.25f..1.0f,
                                steps = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(
                    title = { Text(stringResource(R.string.setting_page_tts_settings)) },
                ) {
                    formItem(
                        headlineContent = { Text(stringResource(R.string.setting_tts_page_default_playback_speed)) },
                        supportingContent = { Text(stringResource(R.string.setting_tts_page_default_playback_speed_description)) },
                        trailingContent = { CardGroupValue("x${"%.1f".format(ttsPlaybackSpeed)}") },
                    ) {
                        Slider(
                            value = ttsPlaybackSpeed,
                            onValueChange = {
                                ttsPlaybackSpeed = (it * 10).roundToInt() / 10f
                            },
                            onValueChangeFinished = {
                                vm.updateSettings {
                                    it.copy(defaultTTSPlaybackSpeed = ttsPlaybackSpeed)
                                }
                            },
                            valueRange = 0.5f..2.0f,
                            steps = 14,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    switchItem(
                        checked = displaySetting.ttsOnlyReadQuoted,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(ttsOnlyReadQuoted = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_tts_only_read_quoted_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_tts_only_read_quoted_title)) },
                    )
                    switchItem(
                        checked = displaySetting.ttsOnlyReadOutsideBrackets,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(ttsOnlyReadOutsideBrackets = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_tts_read_outside_brackets_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_tts_read_outside_brackets_title)) },
                    )
                    switchItem(
                        checked = displaySetting.autoPlayTTSAfterGeneration,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(autoPlayTTSAfterGeneration = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_auto_play_tts_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_auto_play_tts_title)) },
                    )
                    switchItem(
                        checked = displaySetting.voiceModeListenWhileReplying,
                        onCheckedChange = { updateDisplaySetting(displaySetting.copy(voiceModeListenWhileReplying = it)) },
                        supportingContent = { Text(stringResource(R.string.setting_display_page_voice_listen_while_replying_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_display_page_voice_listen_while_replying_title)) },
                    )
                }
            }
        }
    }
}
