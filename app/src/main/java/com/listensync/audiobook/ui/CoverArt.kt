package com.listensync.audiobook.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.listensync.audiobook.ui.theme.surfaceBorder
import com.listensync.audiobook.R
import java.io.File

@Composable
fun CoverArt(
    file: File?,
    modifier: Modifier = Modifier,
    decodeSize: Dp = Dp.Unspecified,
    shape: Shape = MaterialTheme.shapes.small,
) {
    val framed = modifier.clip(shape).border(surfaceBorder(), shape)
    val placeholder = painterResource(R.drawable.ic_cover_placeholder)
    if (file == null) {
        Image(placeholder, contentDescription = null, modifier = framed, contentScale = ContentScale.Crop)
    } else {
        val context = LocalContext.current
        val pixels = with(LocalDensity.current) {
            if (decodeSize == Dp.Unspecified) null else decodeSize.roundToPx().coerceAtLeast(1)
        }
        val request = remember(context, file, pixels) {
            ImageRequest.Builder(context).data(file).crossfade(true)
                .apply { if (pixels != null) size(pixels) }
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            modifier = framed,
            contentScale = ContentScale.Crop,
            placeholder = placeholder,
            error = placeholder,
        )
    }
}
