package com.anthonyla.hotaru.ui.kit

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.meta.spatial.uiset.theme.interFontFamily
import com.meta.spatial.uiset.theme.SpatialTheme

/**
 * visionOS's text field, recessed into the glass. It is Material's because the UI set's cannot mask a password, which
 * [KeyboardType.Password] does here. The keyboard's Done calls [onSubmit].
 */
@Composable
fun TextInput(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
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
    // Material sizes these itself as the label floats; only the typeface is the app's.
    val labelText: @Composable () -> Unit = { Text(label, fontFamily = interFontFamily) }
    val placeholderText: (@Composable () -> Unit)? = placeholder?.let { { Text(it, color = HotaruColors.TextTertiary, fontFamily = interFontFamily) } }
    val keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done)
    val onKeyboardAction = KeyboardActionHandler { onSubmit() }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = HotaruColors.Text, unfocusedBorderColor = Color.Transparent,
        focusedLabelColor = HotaruColors.Text, unfocusedLabelColor = HotaruColors.TextSecondary, cursorColor = HotaruColors.Text,
        focusedContainerColor = HotaruColors.Recess, unfocusedContainerColor = HotaruColors.Recess,
    )
    if (keyboardType == KeyboardType.Password) {
        OutlinedSecureTextField(
            state = state,
            modifier = fieldModifier,
            label = { labelText() },
            placeholder = placeholderText,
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
