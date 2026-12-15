package com.nuvio.tv

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import coil3.BitmapImage
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private const val SIDEBAR_BACKDROP_SETTLE_MS = 250L
private const val SIDEBAR_BACKDROP_WIDTH = 24
private const val SIDEBAR_BACKDROP_HEIGHT = 14

internal val LocalSidebarBackdropRequest = compositionLocalOf<MutableState<ImageRequest?>?> { null }

@Composable
internal fun ReportSidebarBackdrop(
    artwork: () -> ImageRequest?,
    visible: () -> Boolean = { true }
) {
    val backdrop = LocalSidebarBackdropRequest.current ?: return
    val latestArtwork = rememberUpdatedState(artwork)
    val latestVisible = rememberUpdatedState(visible)
    LaunchedEffect(backdrop) {
        snapshotFlow { latestVisible.value() to latestArtwork.value() }.collect { (isVisible, loaded) ->
            // Keep the previous preview while the new backdrop is still loading.
            if (!isVisible || loaded != null) backdrop.value = if (isVisible) loaded else null
        }
    }
    DisposableEffect(backdrop) {
        onDispose { backdrop.value = null }
    }
}

@Composable
internal fun rememberSidebarBackdropThumbnail(request: State<ImageRequest?>?): State<ImageBitmap?>? {
    if (request == null) return null
    val context = LocalContext.current
    val thumbnail = remember(request) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context, request) {
        snapshotFlow { request.value }.collectLatest { image ->
            if (image != null) delay(SIDEBAR_BACKDROP_SETTLE_MS)
            thumbnail.value = image?.let { loadCachedThumbnail(context, it) }
        }
    }
    return thumbnail
}

private suspend fun loadCachedThumbnail(context: Context, artwork: ImageRequest): ImageBitmap? =
    withContext(Dispatchers.IO) {
        val cacheKey = artwork.diskCacheKey ?: (artwork.data as? String) ?: return@withContext null
        val imageLoader = context.imageLoader
        try {
            // Read the cached original directly, so the thumbnail cannot trigger a network fetch.
            imageLoader.diskCache?.openSnapshot(cacheKey)?.use { snapshot ->
                val request = ImageRequest.Builder(context)
                    .data(snapshot.data.toFile())
                    .size(SIDEBAR_BACKDROP_WIDTH, SIDEBAR_BACKDROP_HEIGHT)
                    .precision(Precision.EXACT)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .build()
                val result = imageLoader.execute(request) as? SuccessResult
                (result?.image as? BitmapImage)?.bitmap?.asImageBitmap()
            }
        } catch (_: IOException) {
            null
        }
    }
