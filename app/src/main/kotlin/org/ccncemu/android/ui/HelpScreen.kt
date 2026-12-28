package org.ccncemu.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.ccncemu.android.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpScreen(onBack: () -> Unit) {
    val sections = listOf(
        R.string.help_firmware_title to R.string.help_firmware, R.string.help_speed_title to R.string.help_speed,
        R.string.help_keys_title to R.string.help_keys, R.string.help_limits_title to R.string.help_limits,
        R.string.help_licences_title to R.string.help_licences,
    )
    val assets = LocalContext.current.assets
    val licences = remember { assets.list(LICENCES).orEmpty().sorted() }
    var licence by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.help_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.action_back)) } },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxWidth().padding(padding).verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 680.dp).padding(20.dp, 8.dp), Arrangement.spacedBy(20.dp)) {
                sections.forEach { (title, text) ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                FlowRow {
                    licences.forEach { name -> TextButton(onClick = { licence = name }) { Text(name.removeSuffix(".txt")) } }
                }
            }
        }
    }
    licence?.let { name ->
        val lines = remember(name) { assets.open("$LICENCES/$name").bufferedReader().readLines() }
        AlertDialog(
            onDismissRequest = { licence = null },
            confirmButton = { TextButton(onClick = { licence = null }) { Text(stringResource(R.string.action_close)) } },
            title = { Text(name.removeSuffix(".txt")) },
            text = { LazyColumn { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } },
        )
    }
}

/** Filled by the scripts that build the other parts of the app. */
private const val LICENCES = "licences"
