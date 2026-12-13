package com.naaammme.bbspace.core.designsystem.component

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import kotlinx.coroutines.launch

@Composable
fun Modifier.copyTextOnLongPress(
    text: String,
    label: String
): Modifier = if (text.isBlank()) {
    this
} else {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    pointerInput(text, label) {
        detectTapGestures(
            onLongPress = {
                scope.launch {
                    clipboard.setClipEntry(ClipData.newPlainText(label, text).toClipEntry())
                }
                Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
            }
        )
    }
}
