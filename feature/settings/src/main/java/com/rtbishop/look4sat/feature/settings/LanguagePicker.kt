package com.rtbishop.look4sat.feature.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import com.rtbishop.look4sat.core.presentation.AppLanguage
import com.rtbishop.look4sat.core.presentation.R
import java.util.Locale

private val languages = mapOf(
    "en-US" to "English", "zh-CN" to "简体中文", "zh-TW" to "繁體中文",
    "es" to "Español", "ru" to "Русский", "si" to "සිංහල", "tr" to "Türkçe", "uk" to "Українська"
)

internal fun languageOption(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) "zh-TW" else "zh-CN"
        "en" -> "en-US"
        else -> locale.language
    }
}

@Composable
internal fun LanguagePicker() {
    val activity = LocalActivity.current ?: return
    val current = languageOption(AppLanguage.selected(activity))
    val options = mapOf("" to stringResource(R.string.language_system)) + languages
    var open by remember { mutableStateOf(false) }
    val title = stringResource(R.string.language_app)
    TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(title, modifier = Modifier.weight(1f))
        Text(options[current] ?: current)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEach { (tag, label) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        leadingContent = { RadioButton(selected = current == tag, onClick = null) },
                        modifier = Modifier.selectable(current == tag, role = Role.RadioButton) {
                            open = false
                            if (current != tag) AppLanguage.select(activity, tag)
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
