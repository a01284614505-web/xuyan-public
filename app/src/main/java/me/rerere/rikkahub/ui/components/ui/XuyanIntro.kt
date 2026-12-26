package me.rerere.rikkahub.ui.components.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.utils.XUYAN_INTRO_REVISION
import me.rerere.rikkahub.utils.shouldOfferXuyanIntro

/** No profile, network calls, or feature enablement: solely a dismissible local introduction. */
@Composable
fun XuyanIntroOnStartup(eligible: Boolean) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("xuyan-intro", Context.MODE_PRIVATE) }
    var dismissed by remember(preferences) {
        mutableStateOf(preferences.getInt("dismissedRevision", 0))
    }
    if (eligible && shouldOfferXuyanIntro(
            BuildConfig.XUYAN_UPDATES_ENABLED,
            BuildConfig.VERSION_CODE.toString().toIntOrNull() ?: 0,
            dismissed,
        )) {
        XuyanIntroDialog(onDismiss = {
            preferences.edit().putInt("dismissedRevision", XUYAN_INTRO_REVISION).apply()
            dismissed = XUYAN_INTRO_REVISION
        })
    }
}

@Composable
fun XuyanIntroDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.xuyan_intro_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.xuyan_intro_attribution), style = MaterialTheme.typography.bodyMedium)
                listOf(
                    R.string.xuyan_intro_chat_title to R.string.xuyan_intro_chat_body,
                    R.string.xuyan_intro_rp_title to R.string.xuyan_intro_rp_body,
                    R.string.xuyan_intro_companion_title to R.string.xuyan_intro_companion_body,
                    R.string.xuyan_intro_update_title to R.string.xuyan_intro_update_body,
                ).forEach { (title, body) ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(stringResource(R.string.xuyan_intro_reopen_hint), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.xuyan_intro_done)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.xuyan_intro_skip)) } },
    )
}
