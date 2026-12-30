package me.rerere.rikkahub.ui.pages.setting

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageUpload
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Megaphone01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.permission.LocalNetworkPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.NotificationPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.rememberLocalNetworkPermissionState
import me.rerere.rikkahub.ui.components.ui.permission.rememberNotificationPermissionState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer
import me.rerere.rikkahub.ui.theme.readingPageTopBarColors
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingPage(vm: SettingVM = koinViewModel()) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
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

    var search by rememberSaveable { mutableStateOf("") }
    var recordsOpen by rememberSaveable { mutableStateOf(false) }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var dataOpen by rememberSaveable { mutableStateOf(false) }
    val query = SettingsQuery(search)
    val nickname = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.setting_page_home_nickname) }
    val profileMatches = query.matches(nickname, stringResource(R.string.setting_page_home_kw_profile))
    val chat = listOf(
        Entry(
            HugeIcons.LookTop,
            stringResource(R.string.setting_page_home_roles, stringResource(R.string.setting_page_assistant)),
            stringResource(R.string.setting_page_home_kw_roles),
            stringResource(R.string.setting_page_home_roles_hint),
        ) { navigate(Screen.Assistant) },
        Entry(
            HugeIcons.Megaphone01,
            stringResource(R.string.setting_page_home_companion),
            stringResource(R.string.setting_page_home_kw_companion),
            stringResource(R.string.setting_page_home_companion_hint),
        ) { navigate(Screen.SettingCompanion) },
        Entry(
            HugeIcons.Notification01,
            stringResource(R.string.setting_page_home_local),
            stringResource(R.string.setting_page_home_kw_local),
            stringResource(R.string.setting_page_home_local_hint),
        ) { navigate(Screen.SettingBackground) },
        Entry(
            HugeIcons.Book01,
            stringResource(R.string.setting_page_home_dreams),
            stringResource(R.string.setting_page_home_kw_dreams),
        ) { navigate(Screen.AssistantMemory(settings.assistantId.toString())) },
        Entry(
            HugeIcons.PaintBoard,
            stringResource(R.string.setting_page_home_chat_ui, stringResource(R.string.setting_page_preferences_ui)),
            stringResource(R.string.setting_page_home_kw_ui) + " " + stringResource(R.string.setting_page_preferences_ui_desc),
        ) { navigate(Screen.SettingPreferencesUI) },
    )
    val common = listOf(
        Entry(
            HugeIcons.Sun01,
            stringResource(R.string.setting_page_home_appearance),
            stringResource(R.string.setting_page_home_kw_theme) + " " + stringResource(R.string.setting_page_preferences_theme),
        ) {
            navigate(Screen.SettingPreferencesTheme)
        },
        Entry(
            HugeIcons.Brain02,
            stringResource(if (settings.isNotConfigured()) R.string.setting_provider_page_title else R.string.setting_page_model_and_services),
            stringResource(R.string.setting_page_home_kw_provider),
        ) { navigate(Screen.SettingProvider) },
        Entry(
            HugeIcons.AiMagic,
            stringResource(R.string.setting_page_default_model),
            stringResource(R.string.setting_page_home_kw_models),
        ) { navigate(Screen.SettingModels) },
        Entry(
            HugeIcons.Settings03,
            stringResource(R.string.setting_page_preferences),
            stringResource(R.string.setting_page_home_kw_preferences),
        ) { navigate(Screen.SettingPreferences) },
        Entry(
            HugeIcons.SmartPhone01,
            stringResource(R.string.setting_page_home_permissions),
            stringResource(R.string.setting_page_home_kw_permissions),
        ) {
            context.startActivity(
                Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
        },
    )
    val records = listOf(
        Entry(
            HugeIcons.GlobalSearch,
            stringResource(R.string.search_page_title),
            stringResource(R.string.setting_page_home_kw_messages),
        ) { navigate(Screen.MessageSearch) },
        Entry(
            HugeIcons.Book01,
            stringResource(R.string.favorite_page_title),
            stringResource(R.string.setting_page_home_kw_favorites),
        ) { navigate(Screen.Favorite) },
        Entry(
            HugeIcons.Book01,
            stringResource(R.string.history_page_title),
            stringResource(R.string.setting_page_home_kw_history),
        ) { navigate(Screen.History) },
        Entry(
            HugeIcons.Image02,
            stringResource(R.string.media_creation_title),
            stringResource(R.string.setting_page_home_kw_creation),
        ) { navigate(Screen.MediaCreationSessions) },
        Entry(
            HugeIcons.Image02,
            stringResource(R.string.chat_page_menu_image_generation),
            stringResource(R.string.setting_page_home_kw_images),
        ) { navigate(Screen.ImageGen) },
        Entry(
            HugeIcons.AiMagic,
            stringResource(R.string.translator_page_title),
            stringResource(R.string.setting_page_home_kw_translate),
        ) { navigate(Screen.Translator) },
        Entry(
            HugeIcons.Database02,
            stringResource(R.string.stats_page_title),
            stringResource(R.string.setting_page_home_kw_stats),
        ) { navigate(Screen.Stats) },
    )
    val tools = listOf(
        Entry(
            HugeIcons.McpServer,
            stringResource(R.string.setting_page_mcp),
            stringResource(R.string.setting_page_home_kw_mcp),
        ) { navigate(Screen.SettingMcp) },
        Entry(
            HugeIcons.Folder01,
            stringResource(R.string.workspace_page_title),
            stringResource(R.string.setting_page_home_kw_workspace),
        ) { navigate(Screen.Workspaces) },
        Entry(
            HugeIcons.GlobalSearch,
            stringResource(R.string.setting_page_search_service),
            stringResource(R.string.setting_page_home_kw_search),
        ) { navigate(Screen.SettingSearch) },
        Entry(
            HugeIcons.Megaphone01,
            stringResource(R.string.setting_page_tts_service),
            stringResource(R.string.setting_page_home_kw_speech),
        ) { navigate(Screen.SettingSpeech) },
        Entry(
            HugeIcons.Image02,
            stringResource(R.string.setting_page_media),
            stringResource(R.string.setting_page_home_kw_media),
        ) { navigate(Screen.SettingMedia) },
        Entry(
            HugeIcons.Package,
            stringResource(R.string.setting_page_extensions),
            stringResource(R.string.setting_page_home_kw_extensions),
        ) { navigate(Screen.Extensions) },
    )
    val data = listOf(
        Entry(
            HugeIcons.Database02,
            stringResource(R.string.backup_page_title),
            stringResource(R.string.setting_page_home_kw_backup),
        ) { navigate(Screen.Backup) },
        Entry(
            HugeIcons.ImageUpload,
            stringResource(R.string.setting_page_chat_storage),
            stringResource(R.string.setting_page_home_kw_storage),
        ) { navigate(Screen.SettingFiles) },
        Entry(
            HugeIcons.Book01,
            stringResource(R.string.setting_page_about),
            stringResource(R.string.setting_page_home_kw_about),
        ) { navigate(Screen.SettingAbout) },
    )
    val preferences = listOf(
        Entry(
            HugeIcons.Settings03,
            stringResource(R.string.setting_page_preferences_general),
            stringResource(R.string.setting_page_home_kw_general) + " " + stringResource(R.string.setting_page_preferences_general_desc) + " " + stringResource(R.string.subagents_title),
            stringResource(R.string.request_budget_title),
        ) { navigate(Screen.SettingPreferencesGeneral) },
        Entry(
            HugeIcons.Notification01,
            stringResource(R.string.setting_page_preferences_notification),
            stringResource(R.string.setting_page_home_kw_notification) + " " + stringResource(R.string.setting_page_preferences_notification_desc),
        ) { navigate(Screen.SettingPreferencesNotification) },
        Entry(
            HugeIcons.Internet,
            stringResource(R.string.setting_page_preferences_network),
            stringResource(R.string.setting_page_home_kw_network) + " " + stringResource(R.string.setting_page_preferences_network_desc),
        ) { navigate(Screen.SettingPreferencesNetwork) },
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings), style = readingTitleStyle(MaterialTheme.typography.titleLarge)) },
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("search") {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    label = { Text(stringResource(R.string.search_picker_title)) },
                    leadingIcon = { Icon(HugeIcons.GlobalSearch, null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            IconButton(onClick = { search = "" }) {
                                Icon(HugeIcons.Cancel01, stringResource(R.string.skills_page_clear_search))
                            }
                        }
                    },
                )
            }
            if (profileMatches) {
                item("profile") {
                    CardGroup {
                        item(
                            onClick = { nicknameEditState.open(settings.displaySetting.userNickname) },
                            headlineContent = { Text(nickname) },
                            leadingContent = {
                                UIAvatar(
                                    name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                                    value = settings.displaySetting.userAvatar,
                                    onUpdate = { avatar -> vm.updateSettings { it.copy(displaySetting = it.displaySetting.copy(userAvatar = avatar)) } },
                                    modifier = Modifier.size(48.dp),
                                )
                            },
                        )
                    }
                }
            }
            if (!query.isBlank) {
                val matches = (chat + common + records + tools + data + preferences).filter {
                    query.matches(it.label, it.keywords, it.hint.orEmpty())
                }
                if (!profileMatches && matches.isEmpty()) {
                    item { Text(stringResource(R.string.search_page_no_results)) }
                }
                if (matches.isNotEmpty()) item("results") { CardGroup { destinations(matches) } }
                return@LazyColumn
            }
            item("chat") { CardGroup { destinations(chat) } }
            item("common") { CardGroup { destinations(common) } }
            item("records") {
                MoreSettings(stringResource(R.string.setting_page_home_records), records, recordsOpen) { recordsOpen = !recordsOpen }
            }
            item("tools") {
                MoreSettings(stringResource(R.string.setting_page_home_tools), tools, toolsOpen) { toolsOpen = !toolsOpen }
            }
            item("data") {
                MoreSettings(stringResource(R.string.setting_page_home_data), data, dataOpen) { dataOpen = !dataOpen }
            }
            if (localNetworkPermission?.allRequiredPermissionsGranted == false) {
                item("localNetworkPermission") { LocalNetworkPermissionCard(permissionState = localNetworkPermission) }
            }
            if (notificationPermission?.allRequiredPermissionsGranted == false) {
                item("notificationPermission") { NotificationPermissionCard(permissionState = notificationPermission) }
            }
        }
    }
}

private class Entry(
    val icon: ImageVector,
    val label: String,
    val keywords: String,
    val hint: String? = null,
    val open: () -> Unit,
)

@Composable
private fun MoreSettings(title: String, entries: List<Entry>, expanded: Boolean, toggle: () -> Unit) {
    CardGroup {
        item(
            modifier = Modifier.semantics {
                if (expanded) {
                    collapse { toggle(); true }
                } else {
                    expand { toggle(); true }
                }
            },
            onClick = toggle,
            headlineContent = { Text(title, style = MaterialTheme.typography.titleSmallEmphasized) },
            trailingContent = { Icon(if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01, null) },
        )
        if (expanded) destinations(entries)
    }
}

private fun CardGroupScope.destinations(entries: List<Entry>) {
    entries.forEach { entry ->
        val hint = entry.hint
        item(
            onClick = entry.open,
            leadingContent = { Icon(entry.icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            headlineContent = { Text(entry.label) },
            supportingContent = if (hint == null) null else ({ Text(hint) }),
            trailingContent = { Icon(HugeIcons.ArrowRight01, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        )
    }
}
