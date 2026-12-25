package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageUpload
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Megaphone01
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.permission.LocalNetworkPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.NotificationPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.rememberLocalNetworkPermissionState
import me.rerere.rikkahub.ui.components.ui.permission.rememberNotificationPermissionState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer
import me.rerere.rikkahub.ui.theme.readingPageTopBarColors
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingPage(vm: SettingVM = koinViewModel()) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val navController = LocalNavController.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val localNetworkPermission = rememberLocalNetworkPermissionState()
    val notificationPermission = rememberNotificationPermissionState()
    val navigate: (Screen) -> Unit = { screen ->
        navController.navigate(screen) { launchSingleTop = true }
    }

    // 昵称编辑状态
    val nicknameEditState = useEditState<String> { newNickname ->
        vm.updateSettings {
            it.copy(
                displaySetting = it.displaySetting.copy(
                    userNickname = newNickname
                )
            )
        }
    }

    // 昵称编辑对话框
    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                nicknameEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_nickname))
            },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings), style = readingTitleStyle(MaterialTheme.typography.headlineMedium)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = readingPageTopBarColors(),
            )
        },
        modifier = Modifier.readingBackdrop().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = readingPageContainer(),
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("profile") {
                CardGroup {
                    item(
                        onClick = { nicknameEditState.open(settings.displaySetting.userNickname) },
                        headlineContent = { Text(settings.displaySetting.userNickname.ifBlank { "我的昵称" }) },
                        leadingContent = {
                            UIAvatar(
                                name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                                value = settings.displaySetting.userAvatar,
                                onUpdate = { avatar -> vm.updateSettings { it.copy(displaySetting = it.displaySetting.copy(userAvatar = avatar)) } },
                                modifier = Modifier.size(40.dp),
                            )
                        },
                    )
                }
            }
            item("main") {
                CardGroup {
                    destination(HugeIcons.Brain02, { Text(stringResource(if (settings.isNotConfigured()) R.string.setting_provider_page_title else R.string.setting_page_model_and_services)) }) {
                        navigate(Screen.SettingProvider)
                    }
                    destination(HugeIcons.AiMagic, { Text(stringResource(R.string.setting_page_default_model)) }) { navigate(Screen.SettingModels) }
                    destination(HugeIcons.Sun01, { Text("外观") }) { navigate(Screen.SettingPreferencesTheme) }
                    destination(HugeIcons.Book01, { Text("记忆与梦境") }) { navigate(Screen.AssistantMemory(settings.assistantId.toString())) }
                    destination(HugeIcons.Book01, { Text("主动陪伴") }) { navigate(Screen.SettingCompanion) }
                    destination(HugeIcons.Book01, { Text("本地提醒与陪伴") }) { navigate(Screen.SettingBackground) }
                    destination(HugeIcons.SmartPhone01, { Text("应用权限") }) {
                        context.startActivity(
                            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        )
                    }
                }
            }
            if (localNetworkPermission?.allRequiredPermissionsGranted == false) {
                item("localNetworkPermission") { LocalNetworkPermissionCard(permissionState = localNetworkPermission) }
            }
            if (notificationPermission?.allRequiredPermissionsGranted == false) {
                item("notificationPermission") { NotificationPermissionCard(permissionState = notificationPermission) }
            }
            item("chat-tools") {
                CardGroup(title = { Text("对话与创作") }) {
                    destination(HugeIcons.GlobalSearch, { Text("搜索消息") }) { navigate(Screen.MessageSearch) }
                    destination(HugeIcons.Book01, { Text("收藏") }) { navigate(Screen.Favorite) }
                    destination(HugeIcons.Book01, { Text("历史记录") }) { navigate(Screen.History) }
                    destination(HugeIcons.Image02, { Text("媒体创作") }) { navigate(Screen.MediaCreationSessions) }
                    destination(HugeIcons.Image02, { Text("图像生成") }) { navigate(Screen.ImageGen) }
                    destination(HugeIcons.AiMagic, { Text("翻译") }) { navigate(Screen.Translator) }
                    destination(HugeIcons.Database02, { Text("统计数据") }) { navigate(Screen.Stats) }
                }
            }
            item("tools") {
                CardGroup(title = { Text("工具与连接") }) {
                    destination(HugeIcons.McpServer, { Text(stringResource(R.string.setting_page_mcp)) }) { navigate(Screen.SettingMcp) }
                    destination(HugeIcons.Folder01, { Text("工作区") }) { navigate(Screen.Workspaces) }
                    destination(HugeIcons.GlobalSearch, { Text(stringResource(R.string.setting_page_search_service)) }) { navigate(Screen.SettingSearch) }
                    destination(HugeIcons.Megaphone01, { Text(stringResource(R.string.setting_page_tts_service)) }) { navigate(Screen.SettingSpeech) }
                    destination(HugeIcons.Image02, { Text(stringResource(R.string.setting_page_media)) }) { navigate(Screen.SettingMedia) }
                    destination(HugeIcons.Package, { Text(stringResource(R.string.setting_page_extensions)) }) { navigate(Screen.Extensions) }
                }
            }
            item("data") {
                CardGroup {
                    destination(HugeIcons.Database02, { Text("导入与备份") }) { navigate(Screen.Backup) }
                    destination(HugeIcons.ImageUpload, { Text(stringResource(R.string.setting_page_chat_storage)) }) { navigate(Screen.SettingFiles) }
                    destination(HugeIcons.LookTop, { Text(stringResource(R.string.setting_page_assistant)) }) { navigate(Screen.Assistant) }
                    destination(HugeIcons.Settings03, { Text(stringResource(R.string.setting_page_preferences)) }) { navigate(Screen.SettingPreferences) }
                    destination(HugeIcons.Book01, { Text(stringResource(R.string.setting_page_about)) }) { navigate(Screen.SettingAbout) }
                }
            }
        }
    }
}

private fun CardGroupScope.destination(icon: ImageVector, label: @Composable () -> Unit, onClick: () -> Unit) {
    item(
        onClick = onClick,
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        headlineContent = label,
        trailingContent = { Icon(HugeIcons.ArrowRight01, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}
