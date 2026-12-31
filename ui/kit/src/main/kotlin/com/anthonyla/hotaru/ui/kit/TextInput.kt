package com.anthonyla.hotaru.ui.kit

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.meta.spatial.uiset.theme.SpatialTheme
import com.meta.spatial.uiset.theme.icons.SpatialIcons
import com.meta.spatial.uiset.theme.icons.regular.PasswordHidden
import com.meta.spatial.uiset.theme.icons.regular.PasswordVisible
import com.meta.spatial.uiset.theme.interFontFamily

/** Material provides password masking that the Spatial text field lacks. */
@Composable
fun TextInput(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
) {
    val state = rememberTextFieldState(value)
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { if (it != currentValue) currentOnValueChange(it) }
    }
    val fieldModifier = modifier.heightIn(min = HotaruDimens.hitTargetPrimary)
    val labelText: @Composable () -> Unit = { Text(label, fontFamily = interFontFamily) }
    val placeholderText: (@Composable () -> Unit)? = placeholder?.let {
        { Text(it, color = HotaruColors.TextTertiary, fontFamily = interFontFamily) }
    }
    val keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction)
    val onKeyboardAction = KeyboardActionHandler { onSubmit() }
    val colors =
        OutlinedTextFieldDefaults.colors(
            focusedBorderColor = HotaruColors.Text,
            unfocusedBorderColor = Color.Transparent,
            focusedLabelColor = HotaruColors.Text,
            unfocusedLabelColor = HotaruColors.TextSecondary,
            cursorColor = HotaruColors.Text,
            focusedContainerColor = HotaruColors.Recess,
            unfocusedContainerColor = HotaruColors.Recess,
        )
    if (keyboardType == KeyboardType.Password) {
        var isRevealed by remember { mutableStateOf(false) }
        OutlinedSecureTextField(
            state = state,
            modifier = fieldModifier,
            label = { labelText() },
            placeholder = placeholderText,
            trailingIcon = {
                IconToggleButton(isRevealed, { isRevealed = it }, Modifier.size(HotaruDimens.hitTarget)) {
                    Icon(
                        if (isRevealed) SpatialIcons.Regular.PasswordHidden else SpatialIcons.Regular.PasswordVisible,
                        if (isRevealed) "Hide password" else "Show password",
                    )
                }
            },
            textObfuscationMode = if (isRevealed) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            textStyle = SpatialTheme.typography.body1,
            shape = HotaruShapes.row,
            colors = colors,
        )
    } else {
        OutlinedTextField(
            state = state,
            modifier = fieldModifier,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = { labelText() },
            placeholder = placeholderText,
            keyboardOptions = keyboardOptions,
            onKeyboardAction = onKeyboardAction,
            textStyle = SpatialTheme.typography.body1,
            shape = HotaruShapes.row,
            colors = colors,
        )
    }
}
