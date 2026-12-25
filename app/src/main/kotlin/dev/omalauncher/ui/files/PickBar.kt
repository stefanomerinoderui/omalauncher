package dev.omalauncher.ui.files

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.omalauncher.R
import dev.omalauncher.linux.portal.PickRequest
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.BracketAction

@Composable
internal fun PickBar(
    modifier: Modifier,
    kind: PickRequest.Kind,
    hasSelection: Boolean,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onChooseFolder: () -> Unit,
    onSave: () -> Unit,
) {
    BottomBar(modifier) {
        BracketAction(stringResource(R.string.files_cancel), Palette.muted, onClick = onCancel)
        Spacer(Modifier.weight(1f))
        when (kind) {
            PickRequest.Kind.FILES -> if (hasSelection) BracketAction(stringResource(R.string.files_pick_open), Palette.accent, onClick = onOpen)
            PickRequest.Kind.FOLDER -> BracketAction(stringResource(R.string.files_pick_folder), Palette.accent, onClick = onChooseFolder)
            PickRequest.Kind.SAVE -> BracketAction(stringResource(R.string.files_pick_save), Palette.accent, onClick = onSave)
        }
    }
}
