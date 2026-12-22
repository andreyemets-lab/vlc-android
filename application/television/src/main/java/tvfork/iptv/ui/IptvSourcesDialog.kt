// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.videolan.television.R
import org.videolan.television.ui.preferences.VlcDialogButton
import tvfork.iptv.IptvSource

/**
 * Adds and removes the channel lists.
 *
 * @param onAdd adds the list with this name, address and guide address. Returns false if an address isn't valid
 */
@Composable
internal fun IptvSourcesDialog(
    sources: List<IptvSource>,
    onAdd: (String, String, String) -> Boolean,
    onRemove: (IptvSource) -> Unit,
    onAddFromPhone: () -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var guide by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val phoneFocusRequester = remember { FocusRequester() }
    val addressFocusRequester = remember { FocusRequester() }
    val addFocusRequester = remember { FocusRequester() }
    // Without any list, the dialog is opened to type an address
    val initialFocusRequester = remember { if (sources.isEmpty()) addressFocusRequester else phoneFocusRequester }

    Dialog(onDismissRequest = onDismiss) {
        val leaveField = rememberFieldExit()
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { initialFocusRequester.requestFocus() }
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.width(560.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
            ) {
                Text(
                    text = stringResource(R.string.tvfork_channel_lists),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                sources.forEach { source ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        VlcDialogButton(text = stringResource(R.string.tvfork_remove), onClick = { onRemove(source) })
                    }
                }
                VlcDialogButton(
                    text = stringResource(R.string.tvfork_add_from_phone),
                    onClick = onAddFromPhone,
                    isPrimary = true,
                    focusRequester = phoneFocusRequester,
                    modifier = Modifier.fillMaxWidth()
                )
                AddressField(address, R.string.tvfork_list_address, invalid, Modifier.focusRequester(addressFocusRequester)) {
                    address = it
                    invalid = false
                }
                AddressField(guide, R.string.tvfork_guide_address, invalid && guide.isNotBlank()) {
                    guide = it
                    invalid = false
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.tvfork_list_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { leaveField { addFocusRequester.requestFocus() } }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusProperties { down = addFocusRequester }
                        .exitWithDirectionKeys(LocalFocusManager.current, leaveField)
                )
                if (invalid) Text(
                    text = stringResource(R.string.tvfork_invalid_address),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    VlcDialogButton(text = stringResource(R.string.cancel), onClick = onDismiss)
                    VlcDialogButton(
                        text = stringResource(R.string.tvfork_add),
                        onClick = { if (onAdd(name, address, guide)) onDismiss() else invalid = true },
                        focusRequester = addFocusRequester,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AddressField(value: String, label: Int, isError: Boolean, modifier: Modifier = Modifier, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        isError = isError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = modifier
            .fillMaxWidth()
            .exitWithDirectionKeys(LocalFocusManager.current, rememberFieldExit())
    )
}

/** The text fields keep the up and down keys of some remotes, which would never leave them */
private fun Modifier.exitWithDirectionKeys(focusManager: FocusManager, leaveField: (() -> Unit) -> Unit): Modifier = onPreviewKeyEvent {
    val direction = when (it.key) {
        Key.DirectionUp -> FocusDirection.Up
        Key.DirectionDown -> FocusDirection.Down
        else -> return@onPreviewKeyEvent false
    }
    if (it.type == KeyEventType.KeyDown) leaveField { focusManager.moveFocus(direction) }
    true
}
