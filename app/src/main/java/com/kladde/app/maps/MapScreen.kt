package com.kladde.app.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kladde.app.R
import com.kladde.app.consent.SourceAccess
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeEmptyState
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.SheetHeader
import com.kladde.app.placement.formatCoordinates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * In-memory per-vault store preserving camera, view mode and selected cluster on return.
 */
internal class MapCameraStore {
    private val cameras = mutableMapOf<MapScope, MapCamera>()
    private val selectedClusters = mutableMapOf<MapScope, String?>()
    private val listScopes = mutableSetOf<MapScope>()
    private val namedPageCursors = mutableMapOf<MapScope, List<NamedPlaceCursor>>()

    fun cameraFor(scope: MapScope): MapCamera? = cameras[scope]

    fun saveCamera(
        scope: MapScope,
        camera: MapCamera,
    ) {
        cameras[scope] = camera
    }

    fun selectedClusterFor(scope: MapScope): String? = selectedClusters[scope]

    fun saveSelectedCluster(
        scope: MapScope,
        clusterId: String?,
    ) {
        selectedClusters[scope] = clusterId
    }

    fun showsList(scope: MapScope): Boolean = scope in listScopes

    fun saveListMode(
        scope: MapScope,
        showList: Boolean,
    ) {
        if (showList) listScopes.add(scope) else listScopes.remove(scope)
    }

    fun namedPagesFor(scope: MapScope): List<NamedPlaceCursor> = namedPageCursors[scope].orEmpty()

    fun saveNamedPages(
        scope: MapScope,
        pages: List<NamedPlaceCursor>,
    ) {
        if (pages.isEmpty()) namedPageCursors.remove(scope) else namedPageCursors[scope] = pages
    }

    fun clear() {
        cameras.clear()
        selectedClusters.clear()
        listScopes.clear()
        namedPageCursors.clear()
    }
}

private sealed interface LocalPlacesLoad {
    data object Loading : LocalPlacesLoad

    data object Failed : LocalPlacesLoad

    data class Ready(
        val points: List<MapPoint>,
    ) : LocalPlacesLoad
}

@Composable
internal fun MapScreen(
    scope: MapScope,
    pointsFlow: Flow<List<MapPoint>>,
    tileSession: MapTileSession?,
    cameraStore: MapCameraStore = remember { MapCameraStore() },
    onClose: () -> Unit,
    onOpenEntry: ((String) -> Unit)? = null,
    onOpenPhoto: ((entryId: String, mediaId: String) -> Unit)? = null,
    onOpenSources: (() -> Unit)? = null,
    visitCollectionActive: Boolean = false,
    onStopVisits: (() -> Unit)? = null,
    onClearVisits: (() -> Unit)? = null,
    namedPages: ((NamedPlaceCursor?) -> Flow<NamedPlacePage>)? = null,
) {
    var readAttempt by remember(scope, pointsFlow) { mutableIntStateOf(0) }
    val load by key(scope, pointsFlow, readAttempt) {
        produceState<LocalPlacesLoad>(LocalPlacesLoad.Loading) {
            try {
                pointsFlow.collect { value = LocalPlacesLoad.Ready(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = LocalPlacesLoad.Failed
            }
        }
    }
    val tileStatus by (tileSession?.status ?: flowOf(null)).collectAsState(initial = tileSession?.currentStatus())
    val cacheGeneration by (tileSession?.cacheGeneration ?: flowOf(0L)).collectAsState(initial = 0L)
    val tilesEnabled = tileStatus?.access == SourceAccess.READY

    MapScreenContent(
        scope = scope,
        points = (load as? LocalPlacesLoad.Ready)?.points,
        tilesEnabled = tilesEnabled,
        tileSession = tileSession,
        cacheGeneration = cacheGeneration,
        cameraStore = cameraStore,
        onClose = onClose,
        onOpenEntry = onOpenEntry,
        onOpenPhoto = onOpenPhoto,
        onOpenSources = onOpenSources,
        visitCollectionActive = visitCollectionActive,
        onStopVisits = onStopVisits,
        onClearVisits = onClearVisits,
        onRetryFailedRead = if (load == LocalPlacesLoad.Failed) ({ readAttempt++ }) else null,
        namedPages = namedPages,
    )
}

@Composable
internal fun MapScreenContent(
    scope: MapScope,
    points: List<MapPoint>?,
    tilesEnabled: Boolean,
    tileSession: MapTileSession? = null,
    cacheGeneration: Long = 0L,
    cameraStore: MapCameraStore = remember { MapCameraStore() },
    onClose: () -> Unit,
    onOpenEntry: ((String) -> Unit)? = null,
    onOpenPhoto: ((entryId: String, mediaId: String) -> Unit)? = null,
    onOpenSources: (() -> Unit)? = null,
    visitCollectionActive: Boolean = false,
    onStopVisits: (() -> Unit)? = null,
    onClearVisits: (() -> Unit)? = null,
    onRetryFailedRead: (() -> Unit)? = null,
    namedPages: ((NamedPlaceCursor?) -> Flow<NamedPlacePage>)? = null,
) {
    val colors = KladdeTheme.colors
    val loadedPoints = points.orEmpty()
    val hasVisits = remember(loadedPoints) { loadedPoints.any { it.isVisit } }
    var confirmClearVisits by remember(scope) { mutableStateOf(false) }
    var camera by remember(scope) {
        mutableStateOf(cameraStore.cameraFor(scope) ?: MapProjection.fitCamera(loadedPoints))
    }
    var cameraFitted by remember(scope) { mutableStateOf(cameraStore.cameraFor(scope) != null) }
    var selectedClusterId by remember(scope) { mutableStateOf(cameraStore.selectedClusterFor(scope)) }
    var listMode by remember(scope) { mutableStateOf(cameraStore.showsList(scope)) }
    var pageCursors by remember(scope) { mutableStateOf(cameraStore.namedPagesFor(scope)) }
    var namesRetry by remember(scope) { mutableIntStateOf(0) }
    val names =
        if (namedPages != null && points != null && (listMode || points.isEmpty()) && onRetryFailedRead == null) {
            val cursor = pageCursors.lastOrNull()
            val result by key(scope, cursor, namedPages, namesRetry) {
                produceState<NamedPlacesLoad>(NamedPlacesLoad.Loading) {
                    try {
                        namedPages(cursor).collect { value = NamedPlacesLoad.Ready(it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        value = NamedPlacesLoad.Failed
                    }
                }
            }
            result
        } else {
            null
        }
    val showNames = names != null && (names !is NamedPlacesLoad.Ready || names.page.rows.isNotEmpty() || pageCursors.isNotEmpty())
    var tileFailed by remember(tilesEnabled, cacheGeneration) { mutableStateOf(false) }

    LaunchedEffect(loadedPoints, scope) {
        if (!cameraFitted && loadedPoints.isNotEmpty()) {
            camera = MapProjection.fitCamera(loadedPoints)
            cameraStore.saveCamera(scope, camera)
            cameraFitted = true
        }
    }

    fun updateCamera(next: MapCamera) {
        camera = next
        cameraStore.saveCamera(scope, next)
    }

    fun selectCluster(clusterId: String?) {
        selectedClusterId = clusterId
        cameraStore.saveSelectedCluster(scope, clusterId)
    }

    fun showList(show: Boolean) {
        listMode = show
        cameraStore.saveListMode(scope, show)
    }

    fun changeNamedPage(cursors: List<NamedPlaceCursor>) {
        pageCursors = cursors
        cameraStore.saveNamedPages(scope, cursors)
    }
    // A named-only list remains a list if a coordinate-bearing entry arrives later.
    LaunchedEffect(loadedPoints.isEmpty(), names) {
        if (loadedPoints.isEmpty() && names is NamedPlacesLoad.Ready && names.page.rows.isNotEmpty()) showList(true)
    }

    val cellSize = LocalMapClusterer.cellSizeForZoom(camera.zoom)
    val clusters =
        remember(loadedPoints, cellSize) {
            LocalMapClusterer.cluster(loadedPoints, cellSize)
        }
    val selectedCluster =
        remember(clusters, selectedClusterId) {
            clusters.firstOrNull { it.id == selectedClusterId }
        }

    val title =
        when (scope) {
            MapScope.Journal -> stringResource(R.string.maps_title_journal)
            is MapScope.Month -> stringResource(R.string.maps_title_month, scope.yearMonth)
            is MapScope.Day -> stringResource(R.string.maps_title_day, scope.localDay)
            is MapScope.Entry -> stringResource(R.string.maps_title_entry)
        }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
            SheetHeader(title = title, onClose = onClose)

            // Status bar: offline / tiles failed / mode switch
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (loadedPoints.isNotEmpty()) {
                    MetadataPill(
                        label = stringResource(if (listMode) R.string.maps_show_map else R.string.maps_show_list),
                        contentColor = colors.accentInk,
                        onClick = { showList(!listMode) },
                    )
                }
                if (!tilesEnabled) {
                    val label = stringResource(if (points == null) R.string.maps_tiles_off else R.string.maps_tiles_disabled_banner)
                    if (onOpenSources != null) {
                        TextButton(
                            onClick = onOpenSources,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.secondaryText),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) { Text(label, style = KladdeTheme.typography.chip) }
                    } else {
                        BasicText(
                            label,
                            Modifier.align(Alignment.CenterVertically),
                            style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                        )
                    }
                } else if (tileFailed && points != null) {
                    BasicText(
                        stringResource(R.string.maps_tiles_unavailable_banner),
                        Modifier.align(Alignment.CenterVertically),
                        style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                    )
                }
                if (scope !is MapScope.Entry && visitCollectionActive && onStopVisits != null) {
                    MetadataPill(
                        label = stringResource(R.string.source_stop_visits),
                        onClick = onStopVisits,
                    )
                }
                if (scope !is MapScope.Entry && (hasVisits || visitCollectionActive) && onClearVisits != null) {
                    MetadataPill(
                        label = stringResource(R.string.visit_history_clear),
                        onClick = { confirmClearVisits = true },
                    )
                }
            }

            if (onRetryFailedRead != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicText(
                        stringResource(R.string.maps_read_failed),
                        Modifier.semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = KladdeTheme.typography.section.copy(color = colors.mainText),
                    )
                    BasicText(
                        stringResource(R.string.maps_read_failed_detail),
                        style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                    )
                    KladdeSecondaryButton(stringResource(R.string.action_retry), onRetryFailedRead)
                }
                return@Column
            }

            if (points == null || (loadedPoints.isEmpty() && names == NamedPlacesLoad.Loading)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    BasicText(
                        stringResource(R.string.maps_loading),
                        style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                    )
                }
                return@Column
            }

            if (loadedPoints.isEmpty() && !showNames) {
                KladdeEmptyState(
                    title = stringResource(R.string.maps_empty_title),
                    body = stringResource(R.string.maps_empty_body),
                )
                return@Column
            }

            if (listMode || loadedPoints.isEmpty()) {
                ClusterTextList(
                    clusters = clusters,
                    selectedClusterId = selectedClusterId,
                    onShowClusterOnMap = { cluster ->
                        selectCluster(cluster.id)
                        updateCamera(
                            camera.copy(
                                centerLatE7 = MapProjection.clampLatE7(cluster.centerLatE7),
                                centerLonE7 = cluster.centerLonE7,
                            ),
                        )
                        showList(false)
                    },
                    onOpenEntry = onOpenEntry,
                    onOpenPhoto = onOpenPhoto,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    namedPageNumber = pageCursors.size,
                    namedSectionVisible = showNames,
                    namedItems = {
                        if (showNames && names != null) {
                            namedPlaceItems(
                                names,
                                pageCursors.size,
                                onOpenEntry,
                                onRetry = { namesRetry++ },
                                onNext = { next -> changeNamedPage(pageCursors + next) },
                                onPrevious = { changeNamedPage(pageCursors.dropLast(1)) },
                                onFirst = { changeNamedPage(emptyList()) },
                            )
                        }
                    },
                )
            } else {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 6.dp),
                ) {
                    MapCanvas(
                        camera = camera,
                        clusters = clusters,
                        selectedClusterId = selectedCluster?.id,
                        tilesEnabled = tilesEnabled,
                        tileSession = tileSession,
                        cacheGeneration = cacheGeneration,
                        onCameraGesture = { focus, pan, zoom -> updateCamera(camera.afterGesture(focus, pan, zoom)) },
                        onSelectCluster = { selectCluster(it.id) },
                        onTileLoaded = { tileFailed = false },
                        onTileFailure = { tileFailed = true },
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp))
                                .border(1.dp, colors.controlOutline, RoundedCornerShape(18.dp)),
                    )

                    // Attribution stays visible above controls
                    Surface(
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 10.dp, bottom = 60.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = colors.floatingPanel(useTranslucent = true),
                    ) {
                        BasicText(
                            text = if (tilesEnabled) MapTilePolicy.ATTRIBUTION else stringResource(R.string.maps_offline_attribution),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                        )
                    }

                    // Accessible zoom and fit controls
                    FloatingPanel(
                        modifier =
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp),
                        shape = RoundedCornerShape(18.dp),
                        elevation = 3.dp,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MapControlButton(
                                label = stringResource(R.string.maps_zoom_out),
                                symbol = "−",
                                onClick = { updateCamera(MapProjection.zoomBy(camera, -1f)) },
                            )
                            MapControlButton(
                                label = stringResource(R.string.maps_zoom_in),
                                symbol = "+",
                                onClick = { updateCamera(MapProjection.zoomBy(camera, 1f)) },
                            )
                            MapControlButton(
                                label = stringResource(R.string.maps_fit_all),
                                symbol = stringResource(R.string.maps_fit_short),
                                onClick = { updateCamera(MapProjection.fitCamera(loadedPoints)) },
                            )
                        }
                    }
                }
            }

            // Selected cluster member panel
            if (!listMode && selectedCluster != null) {
                ClusterMemberPanel(
                    cluster = selectedCluster,
                    onClose = { selectCluster(null) },
                    onOpenEntry = onOpenEntry,
                    onOpenPhoto = onOpenPhoto,
                )
            }
        }
    }
    if (confirmClearVisits && onClearVisits != null) {
        AlertDialog(
            onDismissRequest = { confirmClearVisits = false },
            title = { Text(stringResource(R.string.visit_history_clear_title)) },
            text = { Text(stringResource(R.string.visit_history_clear_detail)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearVisits = false
                    onClearVisits()
                }) {
                    Text(stringResource(R.string.visit_history_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearVisits = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun MapControlButton(
    label: String,
    symbol: String,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    Box(
        Modifier
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .widthIn(min = KladdeSpacing.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = symbol,
            style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
        )
    }
}

private fun MapCamera.afterGesture(
    focus: Offset,
    pan: Offset,
    zoom: Float,
): MapCamera = MapProjection.transform(this, focus.x, focus.y, pan.x, pan.y, zoom)

@Composable
internal fun MapCanvas(
    camera: MapCamera,
    clusters: List<MapCluster>,
    selectedClusterId: String?,
    tilesEnabled: Boolean,
    tileSession: MapTileSession?,
    cacheGeneration: Long,
    onCameraGesture: ((Offset, Offset, Float) -> Unit)? = null,
    onSelectCluster: (MapCluster) -> Unit,
    onTileLoaded: () -> Unit = {},
    onTileFailure: () -> Unit = {},
    showCenterCrosshair: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    val gridColor = colors.hairline
    val loadedTiles = remember(tileSession, tilesEnabled, cacheGeneration) { mutableStateMapOf<TileKey, ImageBitmap>() }

    val latestOnCameraGesture by rememberUpdatedState(onCameraGesture)
    val latestOnTileLoaded by rememberUpdatedState(onTileLoaded)
    val latestOnTileFailure by rememberUpdatedState(onTileFailure)
    BoxWithConstraints(
        modifier =
            modifier
                .background(if (colors.isDark) Color(0xFF191A20) else Color(0xFFEFEDE6))
                .then(
                    if (onCameraGesture != null) {
                        Modifier.pointerInput(Unit) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                if (pan != Offset.Zero || zoom != 1f) {
                                    val focus = centroid - Offset(size.width / 2f, size.height / 2f)
                                    latestOnCameraGesture?.invoke(focus, pan, zoom)
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }

        // Consent-gated tile loading: zero requests when tilesEnabled == false
        val tileKeys =
            remember(camera, widthPx.toInt(), heightPx.toInt(), tileSession, tilesEnabled) {
                if (tilesEnabled && tileSession != null) {
                    MapProjection.visibleTiles(camera, widthPx.toInt(), heightPx.toInt())
                } else {
                    emptyList()
                }
            }
        LaunchedEffect(tileKeys, tilesEnabled, tileSession, cacheGeneration) {
            // MapTileSession owns the only across-viewport cache. The renderer holds the active view.
            loadedTiles.retainVisibleTiles(tileKeys)
            if (!tilesEnabled || tileSession == null) return@LaunchedEffect
            val missing = tileKeys.filter { it !in loadedTiles }
            if (missing.isEmpty()) return@LaunchedEffect
            val limiter = Semaphore(4)
            coroutineScope {
                missing
                    .map { key ->
                        async {
                            limiter.withPermit {
                                val result = tileSession.loadTile(key)
                                currentCoroutineContext().ensureActive()
                                when (result) {
                                    is TileResult.Ready -> {
                                        loadedTiles[key] = result.bitmap
                                        latestOnTileLoaded()
                                    }

                                    TileResult.Unavailable -> {
                                        latestOnTileFailure()
                                    }
                                }
                            }
                        }
                    }.awaitAll()
            }
        }

        Canvas(Modifier.fillMaxSize()) {
            val drewTiles =
                if (tileKeys.isEmpty()) {
                    false
                } else {
                    val z = floor(camera.zoom).toInt().coerceIn(MapProjection.MIN_ZOOM.toInt(), MapProjection.MAX_ZOOM.toInt())
                    val scale = 2.0.pow((camera.zoom - z).toDouble()).toFloat()
                    val tilePx = MapProjection.TILE_SIZE_PX * scale
                    val world = MapProjection.worldSizePx(camera.zoom)
                    val centerWorldX = MapProjection.lonToNormX(camera.centerLonE7) * world
                    val centerWorldY = MapProjection.latToNormY(camera.centerLatE7) * world
                    val fullWorldPx = (1 shl z) * tilePx

                    loadedTiles.visitVisibleTiles(tileKeys) { key, bitmap ->
                        var dx = key.x * tilePx - (centerWorldX - size.width / 2f).toFloat()
                        if (dx > size.width) dx -= fullWorldPx
                        if (dx < -tilePx) dx += fullWorldPx
                        val dy = key.y * tilePx - (centerWorldY - size.height / 2f).toFloat()
                        drawImage(
                            image = bitmap,
                            dstOffset = IntOffset(dx.roundToInt(), dy.roundToInt()),
                            dstSize = IntSize(tilePx.roundToInt() + 1, tilePx.roundToInt() + 1),
                        )
                    }
                }

            // Offline/background coordinate graticule when no raster tiles are loaded
            if (!drewTiles) {
                val stepPx = 64f
                var gx = stepPx
                while (gx < size.width) {
                    drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                    gx += stepPx
                }
                var gy = stepPx
                while (gy < size.height) {
                    drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                    gy += stepPx
                }
            }

            if (showCenterCrosshair) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                drawCircle(colors.accent.copy(alpha = 0.2f), radius = 24f, center = Offset(cx, cy))
                drawLine(colors.accent, Offset(cx - 14f, cy), Offset(cx + 14f, cy), strokeWidth = 2.5f)
                drawLine(colors.accent, Offset(cx, cy - 14f), Offset(cx, cy + 14f), strokeWidth = 2.5f)
            }
        }

        // Cluster markers overlaid as accessible touch targets
        val density = LocalDensity.current
        val markerHalfPx = with(density) { KladdeSpacing.minTouchTarget.toPx() } * 0.5f
        val world = MapProjection.worldSizePx(camera.zoom)
        val centerNormX = MapProjection.lonToNormX(camera.centerLonE7)
        val centerNormY = MapProjection.latToNormY(camera.centerLatE7)
        val halfWidth = widthPx * 0.5f
        val halfHeight = heightPx * 0.5f
        val maxVisibleX = widthPx + 48f
        val maxVisibleY = heightPx + 48f
        clusters.forEach { cluster ->
            var dxNorm = cluster.normX - centerNormX
            if (dxNorm > 0.5) dxNorm -= 1.0
            if (dxNorm < -0.5) dxNorm += 1.0
            val posX = (halfWidth + dxNorm * world).toFloat()
            val posY = (halfHeight + (cluster.normY - centerNormY) * world).toFloat()
            if (posX in -48f..maxVisibleX && posY in -48f..maxVisibleY) {
                val isSelected = cluster.id == selectedClusterId
                val markerDescription =
                    pluralStringResource(
                        R.plurals.maps_cluster_description,
                        cluster.count,
                        cluster.count,
                        cluster.points.first().label,
                    )
                Box(
                    modifier =
                        Modifier
                            .offset {
                                IntOffset(
                                    (posX - markerHalfPx).roundToInt(),
                                    (posY - markerHalfPx).roundToInt(),
                                )
                            }.size(KladdeSpacing.minTouchTarget)
                            .clickable(enabled = onCameraGesture != null, role = Role.Button) { onSelectCluster(cluster) }
                            .semantics {
                                contentDescription = markerDescription
                                if (onCameraGesture != null) selected = isSelected
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    val fill =
                        when {
                            isSelected -> colors.accent
                            cluster.allVisits -> colors.secondaryText
                            else -> colors.accentInk
                        }
                    Box(
                        Modifier
                            .size(if (cluster.count > 1) 34.dp else 26.dp)
                            .clip(CircleShape)
                            .background(fill)
                            .border(2.dp, colors.canvas, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = if (cluster.count > 1) cluster.count.toString() else "•",
                            style =
                                KladdeTheme.typography.chip.copy(
                                    color = colors.canvas,
                                    fontWeight = FontWeight.Bold,
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClusterMemberPanel(
    cluster: MapCluster,
    onClose: () -> Unit,
    onOpenEntry: ((String) -> Unit)?,
    onOpenPhoto: ((entryId: String, mediaId: String) -> Unit)? = null,
) {
    val colors = KladdeTheme.colors
    FloatingPanel(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        elevation = 4.dp,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    BasicText(
                        text = pluralStringResource(R.plurals.maps_cluster_count, cluster.count, cluster.count),
                        modifier =
                            Modifier.semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            },
                        style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                    )
                    formatCoordinates(cluster.centerLatE7, cluster.centerLonE7)?.let { coords ->
                        BasicText(
                            text = coords,
                            style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
                        )
                    }
                }
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.action_close))
                }
            }
            KladdeHairline()
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cluster.points, key = { it.id }) { point ->
                    ClusterMemberRow(point = point, onOpenEntry = onOpenEntry, onOpenPhoto = onOpenPhoto)
                }
            }
        }
    }
}

@Composable
private fun ClusterMemberRow(
    point: MapPoint,
    onOpenEntry: ((String) -> Unit)?,
    onOpenPhoto: ((entryId: String, mediaId: String) -> Unit)? = null,
) {
    val colors = KladdeTheme.colors
    val kindLabel =
        when (point.kind) {
            MapPointKind.ENTRY -> stringResource(R.string.maps_kind_entry)
            MapPointKind.PHOTO -> stringResource(R.string.maps_kind_photo)
            MapPointKind.VISIT -> stringResource(R.string.maps_kind_visit)
        }
    val entryId = point.entryId
    val mediaId = point.mediaId
    val openAction: (() -> Unit)? =
        when {
            point.kind == MapPointKind.PHOTO && entryId != null && mediaId != null && onOpenPhoto != null -> {
                { onOpenPhoto(entryId, mediaId) }
            }

            entryId != null && onOpenEntry != null -> {
                { onOpenEntry(entryId) }
            }

            else -> {
                null
            }
        }
    val canOpen = openAction != null
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .clip(RoundedCornerShape(12.dp))
                .then(
                    if (openAction != null) {
                        Modifier.clickable(role = Role.Button, onClick = openAction)
                    } else {
                        Modifier
                    },
                ).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = point.label,
                style = KladdeTheme.typography.body.copy(color = colors.mainText),
            )
            BasicText(
                text = "${point.localDay} · $kindLabel",
                style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
            )
        }
        if (canOpen) {
            BasicText(
                text = stringResource(R.string.maps_open_item),
                style = KladdeTheme.typography.chip.copy(color = colors.accentInk),
            )
        }
    }
}

@Composable
private fun ClusterTextList(
    clusters: List<MapCluster>,
    selectedClusterId: String?,
    onShowClusterOnMap: (MapCluster) -> Unit,
    onOpenEntry: ((String) -> Unit)?,
    onOpenPhoto: ((entryId: String, mediaId: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    namedPageNumber: Int = 0,
    namedSectionVisible: Boolean = false,
    namedItems: LazyListScope.() -> Unit = {},
) {
    val colors = KladdeTheme.colors
    val listState = rememberLazyListState()
    var previousPageNumber by remember { mutableIntStateOf(0) }
    LaunchedEffect(namedPageNumber) {
        if (previousPageNumber != namedPageNumber) {
            previousPageNumber = namedPageNumber
            listState.scrollToItem(if (namedSectionVisible) clusters.size else (clusters.size - 1).coerceAtLeast(0))
        }
    }
    LazyColumn(state = listState, modifier = modifier) {
        items(clusters, key = { it.id }) { cluster ->
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                cluster.points.forEach { point ->
                    ClusterMemberRow(point = point, onOpenEntry = onOpenEntry, onOpenPhoto = onOpenPhoto)
                }
                val coords = formatCoordinates(cluster.centerLatE7, cluster.centerLonE7).orEmpty()
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            pluralStringResource(R.plurals.maps_cluster_count, cluster.count, cluster.count),
                            style =
                                KladdeTheme.typography.secondary.copy(
                                    color = if (cluster.id == selectedClusterId) colors.accentInk else colors.secondaryText,
                                ),
                        )
                        BasicText(coords, style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText))
                    }
                    TextButton(onClick = { onShowClusterOnMap(cluster) }) {
                        Text(stringResource(R.string.maps_view_on_map))
                    }
                }
                KladdeHairline()
            }
        }
        namedItems()
    }
}

/**
 * Collapsible/expandable entry place map header for UI-11 (Entry detail).
 */
@Composable
internal fun EntryPlaceMapHeader(
    latE7: Int,
    lonE7: Int,
    label: String?,
    tileSession: MapTileSession?,
    onOpenFullMap: (() -> Unit)?,
) {
    val colors = KladdeTheme.colors
    val tileStatus by (tileSession?.status ?: flowOf(null)).collectAsState(initial = tileSession?.currentStatus())
    val cacheGeneration by (tileSession?.cacheGeneration ?: flowOf(0L)).collectAsState(initial = 0L)
    val tilesEnabled = tileStatus?.access == SourceAccess.READY
    var expanded by remember(latE7, lonE7) { mutableStateOf(false) }

    if (!tilesEnabled) {
        if (onOpenFullMap != null) {
            MetadataPill(
                label = stringResource(R.string.maps_view_on_map),
                onClick = onOpenFullMap,
            )
        }
        return
    }

    val point =
        remember(latE7, lonE7, label) {
            MapPoint(
                id = "header:$latE7:$lonE7",
                latE7 = latE7,
                lonE7 = lonE7,
                label = label ?: formatCoordinates(latE7, lonE7).orEmpty(),
                localDay = "",
            )
        }
    val clusters = remember(point) { LocalMapClusterer.cluster(listOf(point)) }
    val camera = remember(latE7, lonE7) { MapCamera(latE7, lonE7, 14f) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (expanded) 220.dp else 120.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, colors.controlOutline, RoundedCornerShape(14.dp)),
        ) {
            MapCanvas(
                camera = camera,
                clusters = clusters,
                selectedClusterId = clusters.firstOrNull()?.id,
                tilesEnabled = true,
                tileSession = tileSession,
                cacheGeneration = cacheGeneration,
                onSelectCluster = { onOpenFullMap?.invoke() },
                modifier = Modifier.fillMaxSize(),
            )
            Surface(
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
                shape = RoundedCornerShape(6.dp),
                color = colors.floatingPanel(useTranslucent = true),
            ) {
                BasicText(
                    text = MapTilePolicy.ATTRIBUTION,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetadataPill(
                label = stringResource(if (expanded) R.string.maps_header_collapse else R.string.maps_header_expand),
                onClick = { expanded = !expanded },
            )
            if (onOpenFullMap != null) {
                MetadataPill(
                    label = stringResource(R.string.maps_view_on_map),
                    onClick = onOpenFullMap,
                )
            }
        }
    }
}

/**
 * Compact day map header for UI-21 (Day detail), shown only when online map tiles are
 * authorized and the day has at least one saved coordinate. Fades into the canvas.
 */
@Composable
internal fun DayMapHeader(
    points: List<MapPoint>,
    tileSession: MapTileSession?,
    onOpenFullMap: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val tileStatus by (tileSession?.status ?: flowOf(null)).collectAsState(initial = tileSession?.currentStatus())
    val cacheGeneration by (tileSession?.cacheGeneration ?: flowOf(0L)).collectAsState(initial = 0L)
    val tilesEnabled = tileStatus?.access == SourceAccess.READY
    if (!tilesEnabled || points.isEmpty()) return

    val camera = remember(points) { MapProjection.fitCamera(points) }
    val clusters =
        remember(points, camera.zoom) {
            LocalMapClusterer.cluster(points, LocalMapClusterer.cellSizeForZoom(camera.zoom))
        }

    Box(
        Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onOpenFullMap),
    ) {
        MapCanvas(
            camera = camera,
            clusters = clusters,
            selectedClusterId = null,
            tilesEnabled = true,
            tileSession = tileSession,
            cacheGeneration = cacheGeneration,
            onSelectCluster = { onOpenFullMap() },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(64.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.canvas))),
        )
        Surface(
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            shape = RoundedCornerShape(6.dp),
            color = colors.floatingPanel(useTranslucent = true),
        ) {
            BasicText(
                text = MapTilePolicy.ATTRIBUTION,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
            )
        }
    }
}

/**
 * Interactive place selector dialog for UI-07 ("Select on map") without requiring location permission.
 */
@Composable
internal fun PlaceMapPickerDialog(
    initialLatE7: Int?,
    initialLonE7: Int?,
    tileSession: MapTileSession? = null,
    onCancel: () -> Unit,
    onSelect: (latE7: Int, lonE7: Int) -> Unit,
) {
    val colors = KladdeTheme.colors
    val tileStatus by (tileSession?.status ?: flowOf(null)).collectAsState(initial = tileSession?.currentStatus())
    val cacheGeneration by (tileSession?.cacheGeneration ?: flowOf(0L)).collectAsState(initial = 0L)
    val tilesEnabled = tileStatus?.access == SourceAccess.READY
    var camera by remember(initialLatE7, initialLonE7) {
        mutableStateOf(
            if (initialLatE7 != null && initialLonE7 != null) {
                MapCamera(initialLatE7, LocalMapClusterer.normalizeLonE7(initialLonE7), 13f)
            } else {
                MapProjection.DEFAULT_CAMERA
            },
        )
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 440.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.maps_picker_title),
                    Modifier.semantics { heading() },
                    style = KladdeTheme.typography.section,
                )
                BasicText(
                    text = formatCoordinates(camera.centerLatE7, camera.centerLonE7).orEmpty(),
                    style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, colors.controlOutline, RoundedCornerShape(14.dp)),
                ) {
                    MapCanvas(
                        camera = camera,
                        clusters = emptyList(),
                        selectedClusterId = null,
                        tilesEnabled = tilesEnabled,
                        tileSession = tileSession,
                        cacheGeneration = cacheGeneration,
                        onCameraGesture = { focus, pan, zoom -> camera = camera.afterGesture(focus, pan, zoom) },
                        onSelectCluster = {},
                        showCenterCrosshair = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                    FloatingPanel(
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                        shape = RoundedCornerShape(14.dp),
                        elevation = 2.dp,
                    ) {
                        Row {
                            MapControlButton(
                                label = stringResource(R.string.maps_zoom_out),
                                symbol = "−",
                                onClick = { camera = MapProjection.zoomBy(camera, -1f) },
                            )
                            MapControlButton(
                                label = stringResource(R.string.maps_zoom_in),
                                symbol = "+",
                                onClick = { camera = MapProjection.zoomBy(camera, 1f) },
                            )
                        }
                    }
                }
                BasicText(
                    text = if (tilesEnabled) MapTilePolicy.ATTRIBUTION else stringResource(R.string.maps_offline_attribution),
                    style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    TextButton(onClick = { onSelect(camera.centerLatE7, camera.centerLonE7) }) {
                        Text(stringResource(R.string.composer_apply))
                    }
                }
            }
        }
    }
}
