package com.kladde.app.photos

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.DraftPhotoSource
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaRepository
import com.kladde.app.media.ORIGINAL_THUMBNAIL_MAX_EDGE
import com.kladde.app.media.decodeTimelinePreview
import com.kladde.app.media.originalThumbnailCacheKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal const val VIEWER_MAX_EDGE = 2048
private const val MIN_ZOOM = 1f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val MAX_ZOOM = 4f
private const val BASE_ZOOM_EPSILON = 1.01f
private const val ZOOM_STEP = 0.5f
private const val PAN_STEP_FRACTION = 0.2f
private const val MIN_PAN_STEP_PX = 48f

internal sealed interface LoadedPhoto {
    data object Loading : LoadedPhoto

    data class Ready(
        val bitmap: ImageBitmap,
    ) : LoadedPhoto

    data object Unavailable : LoadedPhoto
}

internal data class PhotoZoomState(
    val scale: Float = MIN_ZOOM,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val isZoomed: Boolean get() = scale > BASE_ZOOM_EPSILON
    val canZoomIn: Boolean get() = scale < MAX_ZOOM - 0.001f
    val canZoomOut: Boolean get() = isZoomed

    fun toggleDoubleTap(
        focal: Offset = Offset.Zero,
        viewport: Size = Size.Zero,
        photo: Size = viewport,
    ): PhotoZoomState =
        if (isZoomed) {
            PhotoZoomState()
        } else {
            transform(
                DOUBLE_TAP_ZOOM / scale,
                0f,
                0f,
                viewport.width,
                viewport.height,
                focal,
                photo,
            )
        }

    fun zoomIn(
        viewportWidth: Float = 0f,
        viewportHeight: Float = 0f,
        step: Float = ZOOM_STEP,
        photo: Size = Size(viewportWidth, viewportHeight),
    ): PhotoZoomState {
        val targetScale = (scale + step).coerceIn(MIN_ZOOM, MAX_ZOOM)
        return transform(
            zoomChange = targetScale / scale,
            panX = 0f,
            panY = 0f,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            photo = photo,
        )
    }

    fun zoomOut(
        viewportWidth: Float = 0f,
        viewportHeight: Float = 0f,
        step: Float = ZOOM_STEP,
        photo: Size = Size(viewportWidth, viewportHeight),
    ): PhotoZoomState {
        val targetScale = (scale - step).coerceIn(MIN_ZOOM, MAX_ZOOM)
        return transform(
            zoomChange = targetScale / scale,
            panX = 0f,
            panY = 0f,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            photo = photo,
        )
    }

    fun reset(): PhotoZoomState = PhotoZoomState()

    fun panBy(
        deltaX: Float,
        deltaY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        photo: Size = Size(viewportWidth, viewportHeight),
    ): PhotoZoomState =
        transform(
            zoomChange = 1f,
            panX = deltaX,
            panY = deltaY,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            photo = photo,
        )

    fun transform(
        zoomChange: Float,
        panX: Float,
        panY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        focal: Offset = Offset(viewportWidth / 2f, viewportHeight / 2f),
        photo: Size = Size(viewportWidth, viewportHeight),
    ): PhotoZoomState {
        val nextScale = (scale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (nextScale <= BASE_ZOOM_EPSILON) return PhotoZoomState()
        if (viewportWidth <= 0f || viewportHeight <= 0f || photo.width <= 0f || photo.height <= 0f) {
            return PhotoZoomState(scale = nextScale)
        }

        val fit = ContentScale.Fit.computeScaleFactor(photo, Size(viewportWidth, viewportHeight))
        val maxOffsetX = ((photo.width * fit.scaleX * nextScale - viewportWidth) / 2f).coerceAtLeast(0f)
        val maxOffsetY = ((photo.height * fit.scaleY * nextScale - viewportHeight) / 2f).coerceAtLeast(0f)
        val ratio = nextScale / scale
        val relativeFocal = focal - Offset(viewportWidth / 2f, viewportHeight / 2f)
        // Retain the image point under the previous centroid, then move it by the fingers' pan.
        val translated = relativeFocal + (Offset(offsetX, offsetY) - relativeFocal) * ratio + Offset(panX, panY)
        return PhotoZoomState(
            scale = nextScale,
            offsetX = translated.x.coerceIn(-maxOffsetX, maxOffsetX),
            offsetY = translated.y.coerceIn(-maxOffsetY, maxOffsetY),
        )
    }
}

internal fun displaySampleSize(
    width: Int,
    height: Int,
    maxEdge: Int,
): Int {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
    val largest = maxOf(width, height)
    return if (largest <= maxEdge) 1 else ((largest - 1) / maxEdge) + 1
}

internal fun decodePhotoBytes(
    bytes: ByteArray,
    size: Int,
    maxEdge: Int,
): Bitmap? {
    if (size <= 0 || size > bytes.size) return null
    val source = ImageDecoder.createSource(bytes, 0, size)
    return try {
        ImageDecoder.decodeBitmap(source) { decoder, header, _ ->
            val width = header.size.width
            val height = header.size.height
            if (width !in 1..20_000 || height !in 1..20_000 || width.toLong() * height > 64_000_000L) {
                throw InvalidPhotoException()
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(displaySampleSize(width, height, maxEdge))
            decoder.setOnPartialImageListener { false }
        }
    } catch (_: IOException) {
        null
    }
}

private fun photoCacheKey(
    mediaId: String,
    maxEdge: Int,
): String? = if (maxEdge <= ORIGINAL_THUMBNAIL_MAX_EDGE) originalThumbnailCacheKey(mediaId, maxEdge) else null

internal suspend fun loadSessionPhoto(
    media: MediaRepository,
    mediaId: String,
    maxEdge: Int,
): LoadedPhoto =
    withContext(Dispatchers.IO) {
        val cacheKey = photoCacheKey(mediaId, maxEdge)
        if (cacheKey != null) {
            media.bitmaps.get(cacheKey)?.let { return@withContext LoadedPhoto.Ready(it) }
        }
        try {
            val result = media.openMedia(mediaId) as? MediaReadResult.Ready ?: return@withContext LoadedPhoto.Unavailable
            decodeOriginalPhoto(media, result, cacheKey, maxEdge)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            LoadedPhoto.Unavailable
        } catch (_: IllegalStateException) {
            LoadedPhoto.Unavailable
        }
    }

internal suspend fun loadDraftSessionPhoto(
    media: MediaRepository,
    draftId: String,
    mediaId: String,
): LoadedPhoto =
    withContext(Dispatchers.IO) {
        try {
            val source = media.openDraftPhotoThumbnail(draftId, mediaId)
            if (source is DraftPhotoSource.Derived) {
                decodeTimelinePreview(media, source.source)?.let { return@withContext LoadedPhoto.Ready(it) }
                // Corrupt derived bytes may fall back only after checking the still-owned draft again.
                return@withContext decodeDraftOriginal(
                    media,
                    mediaId,
                    media.openDraftPhotoThumbnail(
                        draftId,
                        mediaId,
                        preferDerivative = false,
                    ),
                )
            }
            decodeDraftOriginal(media, mediaId, source)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            LoadedPhoto.Unavailable
        } catch (_: IllegalStateException) {
            LoadedPhoto.Unavailable
        } catch (_: IllegalArgumentException) {
            LoadedPhoto.Unavailable
        }
    }

private suspend fun decodeDraftOriginal(
    media: MediaRepository,
    mediaId: String,
    source: DraftPhotoSource,
): LoadedPhoto =
    when (source) {
        is DraftPhotoSource.LegacyCached -> {
            if (media.isOpen()) LoadedPhoto.Ready(source.bitmap) else LoadedPhoto.Unavailable
        }

        is DraftPhotoSource.LegacyOriginal -> {
            decodeOriginalPhoto(
                media,
                source.ready,
                originalThumbnailCacheKey(mediaId, ORIGINAL_THUMBNAIL_MAX_EDGE),
                ORIGINAL_THUMBNAIL_MAX_EDGE,
            )
        }

        else -> {
            LoadedPhoto.Unavailable
        }
    }

private suspend fun decodeOriginalPhoto(
    media: MediaRepository,
    result: MediaReadResult.Ready,
    cacheKey: String?,
    maxEdge: Int,
): LoadedPhoto {
    val context = currentCoroutineContext()
    if (result.byteCount !in 1..MAX_PHOTO_BYTES.toLong()) {
        result.stream.close()
        return LoadedPhoto.Unavailable
    }
    val bitmap =
        result.stream.use { input ->
            val expected = result.byteCount.toInt()
            val payload = ByteArray(expected)
            var count = 0
            while (count < expected) {
                context.ensureActive()
                val n = input.read(payload, count, expected - count)
                if (n <= 0) return@use null
                count += n
            }
            if (input.read() != -1) return@use null
            context.ensureActive()
            decodePhotoBytes(payload, count, maxEdge)
        } ?: return LoadedPhoto.Unavailable
    if (!context.isActiveOrNull()) {
        bitmap.recycle()
        context.ensureActive()
    }
    if (!media.isOpen()) {
        bitmap.recycle()
        return LoadedPhoto.Unavailable
    }
    val image = bitmap.asImageBitmap()
    if (cacheKey != null) media.bitmaps.put(cacheKey, image)
    return LoadedPhoto.Ready(image)
}

private fun kotlin.coroutines.CoroutineContext.isActiveOrNull(): Boolean = this[kotlinx.coroutines.Job]?.isActive != false

@Composable
internal fun rememberSessionPhoto(
    media: MediaRepository,
    mediaId: String,
    maxEdge: Int,
): State<LoadedPhoto> =
    key(media, mediaId, maxEdge) {
        val cacheKey = photoCacheKey(mediaId, maxEdge)
        val cached = if (cacheKey != null) media.bitmaps.get(cacheKey) else null
        val state =
            remember {
                mutableStateOf<LoadedPhoto>(if (cached != null) LoadedPhoto.Ready(cached) else LoadedPhoto.Loading)
            }
        LaunchedEffect(Unit) {
            if (state.value !is LoadedPhoto.Ready) {
                state.value = loadSessionPhoto(media, mediaId, maxEdge)
            }
        }
        DisposableEffect(Unit) {
            onDispose { state.value = LoadedPhoto.Loading }
        }
        state
    }

@Composable
private fun rememberDraftSessionPhoto(
    media: MediaRepository,
    draftId: String,
    mediaId: String,
): State<LoadedPhoto> =
    key(media, draftId, mediaId) {
        val state = remember { mutableStateOf<LoadedPhoto>(LoadedPhoto.Loading) }
        LaunchedEffect(Unit) { state.value = loadDraftSessionPhoto(media, draftId, mediaId) }
        DisposableEffect(Unit) { onDispose { state.value = LoadedPhoto.Loading } }
        state
    }

@Composable
internal fun PhotoThumbnail(
    media: MediaRepository,
    mediaId: String,
    description: String,
    size: Dp = 72.dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    draftId: String? = null,
) {
    val photo by if (draftId == null) {
        rememberSessionPhoto(media, mediaId, ORIGINAL_THUMBNAIL_MAX_EDGE)
    } else {
        rememberDraftSessionPhoto(media, draftId, mediaId)
    }
    val colors = KladdeTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val clickModifier =
        if (onClick == null) {
            Modifier
        } else {
            Modifier.clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
        }
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(colors.chipBackground)
            .then(clickModifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        when (val current = photo) {
            LoadedPhoto.Loading -> {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }

            is LoadedPhoto.Ready -> {
                Image(
                    bitmap = current.bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            LoadedPhoto.Unavailable -> {
                Text(
                    text = stringResource(R.string.photo_unavailable_short),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                )
            }
        }
    }
}

@Composable
internal fun PhotoViewerDialog(
    media: MediaRepository,
    mediaIds: List<String>,
    initialIndex: Int,
    onClose: () -> Unit,
) {
    PhotoViewerSurface(mediaIds.size, initialIndex, onClose) { page ->
        val mediaId = mediaIds[page]
        rememberSessionPhoto(media, mediaId, VIEWER_MAX_EDGE).value
    }
}

@Composable
internal fun PhotoViewerSurface(
    count: Int,
    initialIndex: Int,
    onClose: () -> Unit,
    action: (@Composable (Int) -> Unit)? = null,
    photoAt: @Composable (Int) -> LoadedPhoto,
) {
    if (count == 0) return
    val clampedInitial = initialIndex.coerceIn(0, count - 1)
    val pagerState = rememberPagerState(initialPage = clampedInitial) { count }
    val scope = rememberCoroutineScope()
    val reducedMotion = KladdeTheme.reducedMotion
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val closeFocusRequester = remember { FocusRequester() }
    val previousFocusRequester = remember { FocusRequester() }
    val nextFocusRequester = remember { FocusRequester() }
    val panLeftFocusRequester = remember { FocusRequester() }
    val panDownFocusRequester = remember { FocusRequester() }
    val panRightFocusRequester = remember { FocusRequester() }
    val zoomOutFocusRequester = remember { FocusRequester() }
    val zoomInFocusRequester = remember { FocusRequester() }
    var photoSurfaceFocused by remember { mutableStateOf(false) }
    var currentZoom by remember { mutableStateOf(PhotoZoomState()) }
    var activeViewport by remember { mutableStateOf(IntSize.Zero) }
    var activePhotoSize by remember { mutableStateOf<Size?>(null) }

    fun goToPage(target: Int) {
        val clamped = target.coerceIn(0, count - 1)
        if (clamped != pagerState.currentPage) {
            scope.launch {
                if (reducedMotion) {
                    pagerState.scrollToPage(clamped)
                } else {
                    pagerState.animateScrollToPage(clamped)
                }
            }
        }
    }

    fun panStepX(): Float = (activeViewport.width * PAN_STEP_FRACTION).coerceAtLeast(MIN_PAN_STEP_PX)

    fun panStepY(): Float = (activeViewport.height * PAN_STEP_FRACTION).coerceAtLeast(MIN_PAN_STEP_PX)

    fun resolvedPhotoSize(): Size = activePhotoSize ?: activeViewport.toPhotoViewport()

    fun zoomIn() {
        currentZoom =
            currentZoom.zoomIn(
                viewportWidth = activeViewport.width.toFloat(),
                viewportHeight = activeViewport.height.toFloat(),
                photo = resolvedPhotoSize(),
            )
    }

    fun zoomOut() {
        val wasZoomed = currentZoom.isZoomed
        val next =
            currentZoom.zoomOut(
                viewportWidth = activeViewport.width.toFloat(),
                viewportHeight = activeViewport.height.toFloat(),
                photo = resolvedPhotoSize(),
            )
        currentZoom = next
        if (wasZoomed && !next.isZoomed) {
            focusRequester.requestFocus()
        }
    }

    fun resetZoom() {
        val wasZoomed = currentZoom.isZoomed
        currentZoom = currentZoom.reset()
        if (wasZoomed) {
            focusRequester.requestFocus()
        }
    }

    fun tryPan(
        deltaX: Float,
        deltaY: Float,
    ): Boolean {
        val next =
            currentZoom.panBy(
                deltaX = deltaX,
                deltaY = deltaY,
                viewportWidth = activeViewport.width.toFloat(),
                viewportHeight = activeViewport.height.toFloat(),
                photo = resolvedPhotoSize(),
            )
        if (next.scale == currentZoom.scale &&
            next.offsetX == currentZoom.offsetX &&
            next.offsetY == currentZoom.offsetY
        ) {
            return false
        }
        currentZoom = next
        return true
    }

    fun pan(
        deltaX: Float,
        deltaY: Float,
    ) {
        tryPan(deltaX, deltaY)
    }

    LaunchedEffect(pagerState.currentPage) {
        currentZoom = PhotoZoomState()
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Dialog(
        onDismissRequest = onClose,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                securePolicy = SecureFlagPolicy.Inherit,
            ),
    ) {
        BackHandler(onBack = onClose)
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .safeDrawingPadding()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.key) {
                        Key.Plus, Key.Equals, Key.NumPadAdd -> {
                            zoomIn()
                            true
                        }

                        Key.Minus, Key.NumPadSubtract -> {
                            zoomOut()
                            true
                        }

                        Key.Zero, Key.NumPad0 -> {
                            resetZoom()
                            true
                        }

                        Key.Escape -> {
                            onClose()
                            true
                        }

                        else -> {
                            false
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRequester(focusRequester)
                    .focusProperties {
                        up = closeFocusRequester
                        down =
                            when {
                                currentZoom.isZoomed -> panDownFocusRequester
                                currentZoom.canZoomIn -> zoomInFocusRequester
                                currentZoom.canZoomOut -> zoomOutFocusRequester
                                else -> closeFocusRequester
                            }
                        left =
                            when {
                                count > 1 && pagerState.currentPage > 0 -> previousFocusRequester
                                currentZoom.isZoomed -> panLeftFocusRequester
                                else -> closeFocusRequester
                            }
                        right =
                            when {
                                count > 1 && pagerState.currentPage < count - 1 -> nextFocusRequester
                                currentZoom.isZoomed -> panRightFocusRequester
                                else -> closeFocusRequester
                            }
                    }.onFocusChanged { photoSurfaceFocused = it.isFocused }
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || !photoSurfaceFocused) return@onKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft -> {
                                if (currentZoom.isZoomed) {
                                    if (tryPan(panStepX(), 0f)) true else focusManager.moveFocus(FocusDirection.Left)
                                } else if (count > 1 && pagerState.currentPage > 0) {
                                    goToPage(pagerState.currentPage - 1)
                                    true
                                } else {
                                    focusManager.moveFocus(FocusDirection.Left)
                                }
                            }

                            Key.DirectionRight -> {
                                if (currentZoom.isZoomed) {
                                    if (tryPan(-panStepX(), 0f)) true else focusManager.moveFocus(FocusDirection.Right)
                                } else if (count > 1 && pagerState.currentPage < count - 1) {
                                    goToPage(pagerState.currentPage + 1)
                                    true
                                } else {
                                    focusManager.moveFocus(FocusDirection.Right)
                                }
                            }

                            Key.DirectionUp -> {
                                if (currentZoom.isZoomed) {
                                    if (tryPan(0f, panStepY())) true else focusManager.moveFocus(FocusDirection.Up)
                                } else {
                                    focusManager.moveFocus(FocusDirection.Up)
                                }
                            }

                            Key.DirectionDown -> {
                                if (currentZoom.isZoomed) {
                                    if (tryPan(0f, -panStepY())) true else focusManager.moveFocus(FocusDirection.Down)
                                } else {
                                    focusManager.moveFocus(FocusDirection.Down)
                                }
                            }

                            else -> {
                                false
                            }
                        }
                    }.focusable(),
            ) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !currentZoom.isZoomed,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val isCurrentPage = page == pagerState.currentPage
                    ZoomablePhoto(
                        photo = photoAt(page),
                        pageKey = page,
                        label = stringResource(R.string.photo_viewer_item_label, page + 1, count),
                        zoom = if (isCurrentPage) currentZoom else PhotoZoomState(),
                        isCurrentPage = isCurrentPage,
                        onViewportChange = { viewportSize, photoSize ->
                            if (isCurrentPage) {
                                activeViewport = viewportSize
                                activePhotoSize = photoSize
                            }
                        },
                        onZoomChange = { if (isCurrentPage) currentZoom = it },
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onClose,
                    modifier =
                        Modifier
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .focusRequester(closeFocusRequester),
                ) {
                    Text(stringResource(R.string.action_close), color = Color.White)
                }
                val positionAnnouncement =
                    stringResource(
                        R.string.photo_viewer_item_label,
                        pagerState.currentPage + 1,
                        count,
                    )
                Box(
                    modifier =
                        Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                            this[SemanticsProperties.Text] = listOf(AnnotatedString(positionAnnouncement))
                        },
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.photo_viewer_position,
                                pagerState.currentPage + 1,
                                count,
                            ),
                        style = KladdeTheme.typography.monoMeta,
                        color = Color.White,
                        modifier = Modifier.semantics { hideFromAccessibility() },
                    )
                }
            }
            if (count > 1) {
                PhotoViewerControlButton(
                    icon = DesignIcon.Chevron,
                    contentDescription = stringResource(R.string.photo_viewer_previous),
                    enabled = pagerState.currentPage > 0,
                    rotationZ = 180f,
                    modifier =
                        Modifier
                            .align(Alignment.CenterStart)
                            .padding(horizontal = 12.dp)
                            .focusRequester(previousFocusRequester),
                    onClick = { goToPage(pagerState.currentPage - 1) },
                )
                PhotoViewerControlButton(
                    icon = DesignIcon.Chevron,
                    contentDescription = stringResource(R.string.photo_viewer_next),
                    enabled = pagerState.currentPage < count - 1,
                    modifier =
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(horizontal = 12.dp)
                            .focusRequester(nextFocusRequester),
                    onClick = { goToPage(pagerState.currentPage + 1) },
                )
            }
            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(KladdeSpacing.control),
            ) {
                if (currentZoom.isZoomed) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.control),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhotoViewerControlButton(
                            icon = DesignIcon.ArrowLeft,
                            contentDescription = stringResource(R.string.photo_viewer_pan_left),
                            modifier = Modifier.focusRequester(panLeftFocusRequester),
                            onClick = { pan(panStepX(), 0f) },
                        )
                        PhotoViewerControlButton(
                            icon = DesignIcon.ArrowUp,
                            contentDescription = stringResource(R.string.photo_viewer_pan_up),
                            onClick = { pan(0f, panStepY()) },
                        )
                        PhotoViewerControlButton(
                            icon = DesignIcon.ArrowDown,
                            contentDescription = stringResource(R.string.photo_viewer_pan_down),
                            modifier = Modifier.focusRequester(panDownFocusRequester),
                            onClick = { pan(0f, -panStepY()) },
                        )
                        PhotoViewerControlButton(
                            icon = DesignIcon.ArrowRight,
                            contentDescription = stringResource(R.string.photo_viewer_pan_right),
                            modifier = Modifier.focusRequester(panRightFocusRequester),
                            onClick = { pan(-panStepX(), 0f) },
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(KladdeSpacing.control),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhotoViewerControlButton(
                        icon = DesignIcon.Minus,
                        contentDescription = stringResource(R.string.photo_viewer_zoom_out),
                        enabled = currentZoom.canZoomOut,
                        modifier = Modifier.focusRequester(zoomOutFocusRequester),
                        onClick = ::zoomOut,
                    )
                    PhotoViewerControlButton(
                        icon = DesignIcon.Reset,
                        contentDescription = stringResource(R.string.photo_viewer_zoom_reset),
                        enabled = currentZoom.isZoomed,
                        onClick = ::resetZoom,
                    )
                    PhotoViewerControlButton(
                        icon = DesignIcon.Add,
                        contentDescription = stringResource(R.string.photo_viewer_zoom_in),
                        enabled = currentZoom.canZoomIn,
                        modifier = Modifier.focusRequester(zoomInFocusRequester),
                        onClick = ::zoomIn,
                    )
                }
                if (action != null) {
                    action(pagerState.settledPage)
                }
            }
        }
    }
}

@Composable
private fun PhotoViewerControlButton(
    icon: DesignIcon,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    rotationZ: Float = 0f,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val iconColor = if (enabled) colors.mainText else colors.mainText.copy(alpha = 0.38f)
    FloatingIconButton(
        onClick = onClick,
        contentDescription = contentDescription,
        modifier = modifier,
        enabled = enabled,
    ) {
        Box(Modifier.graphicsLayer { this.rotationZ = rotationZ }) {
            DesignGlyph(icon = icon, color = iconColor)
        }
    }
}

@Composable
private fun ZoomablePhoto(
    photo: LoadedPhoto,
    pageKey: Int,
    label: String,
    zoom: PhotoZoomState,
    isCurrentPage: Boolean,
    onViewportChange: (IntSize, Size?) -> Unit,
    onZoomChange: (PhotoZoomState) -> Unit,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val latestZoom = remember { mutableStateOf(zoom) }
    latestZoom.value = zoom
    val latestOnZoomChange by rememberUpdatedState(onZoomChange)
    val photoSize = (photo as? LoadedPhoto.Ready)?.bitmap?.let { Size(it.width.toFloat(), it.height.toFloat()) }

    fun updateZoom(next: PhotoZoomState) {
        latestZoom.value = next
        latestOnZoomChange(next)
    }

    LaunchedEffect(isCurrentPage, viewport, photoSize) {
        if (isCurrentPage && viewport != IntSize.Zero) {
            onViewportChange(viewport, photoSize)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged {
                viewport = it
                if (isCurrentPage) onViewportChange(it, photoSize)
            }.pointerInput(pageKey, photoSize) {
                val size = photoSize ?: return@pointerInput
                detectTapGestures(onDoubleTap = { point ->
                    updateZoom(latestZoom.value.toggleDoubleTap(point, viewport.toPhotoViewport(), size))
                })
            }.pointerInput(pageKey, photoSize) {
                val size = photoSize ?: return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val active = latestZoom.value
                        val multiTouch = event.changes.count { it.pressed } >= 2
                        if (multiTouch || active.isZoomed) {
                            val focal = event.calculateCentroid(useCurrent = false)
                            if (focal != Offset.Unspecified) {
                                val pan = event.calculatePan()
                                val next =
                                    active.transform(
                                        zoomChange = event.calculateZoom(),
                                        panX = pan.x,
                                        panY = pan.y,
                                        viewportWidth = viewport.width.toFloat(),
                                        viewportHeight = viewport.height.toFloat(),
                                        focal = focal,
                                        photo = size,
                                    )
                                if (next != active) updateZoom(next)
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        when (val current = photo) {
            LoadedPhoto.Loading -> {
                CircularProgressIndicator(color = Color.White)
            }

            is LoadedPhoto.Ready -> {
                Image(
                    bitmap = current.bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom.scale
                                scaleY = zoom.scale
                                translationX = zoom.offsetX
                                translationY = zoom.offsetY
                            },
                )
            }

            LoadedPhoto.Unavailable -> {
                Text(
                    text = stringResource(R.string.photo_unavailable),
                    style = KladdeTheme.typography.body,
                    color = Color.White,
                )
            }
        }
    }
}

private fun IntSize.toPhotoViewport() = Size(width.toFloat(), height.toFloat())
