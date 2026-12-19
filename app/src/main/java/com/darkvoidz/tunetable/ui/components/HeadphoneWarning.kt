package com.darkvoidz.tunetable.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.darkvoidz.tunetable.R
import com.darkvoidz.tunetable.data.settings.VinylSettings
import com.darkvoidz.tunetable.ui.theme.Accent

/**
 * A word of caution when Vinyl sound or Lo-fi goes on with earphones or
 * headphones in: its crackle, echo and pitch drift can be tiring that close
 * to the ear, and give some people a headache. Shown once per switch-on, with
 * a "Don't show this again" box. Composed at the root of the activity, so it
 * shows over the player as well as over the pages.
 */
@Composable
fun HeadphoneWarning() {
    val show by VinylSettings.headphoneWarning.collectAsStateWithLifecycle()
    if (!show) return
    var dontShow by remember { mutableStateOf(false) }
    val close = {
        if (dontShow) VinylSettings.stopHeadphoneWarnings() else VinylSettings.headphoneWarning.value = false
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.headphone_warning_title)) },
        text = {
            Column {
                Text(stringResource(R.string.headphone_warning_body))
                Row(
                    Modifier
                        .padding(top = 14.dp)
                        .clickable { dontShow = !dontShow },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = dontShow,
                        onCheckedChange = { dontShow = it },
                        colors = CheckboxDefaults.colors(checkedColor = Accent.Fill, checkmarkColor = Accent.OnFill),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.dont_show_again), color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.headphone_warning_ok), color = Accent.Icon) }
        },
    )
}
