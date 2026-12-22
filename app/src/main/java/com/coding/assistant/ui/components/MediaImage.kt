package com.coding.assistant.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import com.coding.assistant.R
import com.coding.assistant.ui.AttachmentImporter
import com.coding.assistant.ui.theme.MatrixGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MediaImage(path: String, maxSide: Int, scale: ContentScale, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, path, maxSide) {
        value = withContext(Dispatchers.IO) { runCatching { decode(path, maxSide) }.getOrNull() }
    }
    val shown = bitmap
    if (shown != null) Image(shown, stringResource(R.string.attached_image), modifier, contentScale = scale)
    else Icon(Icons.Default.Image, stringResource(R.string.attached_image), modifier, tint = MatrixGreen)
}

private fun decode(path: String, maxSide: Int): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, options)
    options.inSampleSize = AttachmentImporter.sampleSize(options.outWidth, options.outHeight, maxSide)
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(path, options)?.asImageBitmap()
}
