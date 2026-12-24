package app.driftx

import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as SysSettings
import android.webkit.MimeTypeMap
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.LinearEasing
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.core.content.ContextCompat
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicText
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlin.math.PI
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.geometry.Size

// ------------------------------------------------------------------ tokens (design/tokens.json)

private fun geist(w: Int) = Font(R.font.geist, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private fun mono(w: Int) = Font(R.font.geist_mono, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
val Geist = FontFamily(geist(400), geist(500), geist(600))
val GeistMono = FontFamily(mono(400), mono(500))

data class Palette(val bg: Color, val fg: Color, val g1: Color, val g2: Color)
private val DarkPal = Palette(Color(0xFF000000), Color(0xFFFFFFFF), Color(0xFF8A8A8A), Color(0xFF2A2A2A))
private val LightPal = Palette(Color(0xFFFFFFFF), Color(0xFF000000), Color(0xFF757575), Color(0xFFD5D5D5))
val LocalPal = staticCompositionLocalOf { DarkPal }

/** design/motion.json springs: damping ratio + response (ms) → Compose stiffness. */
private fun <T> settle() = spring<T>(dampingRatio = 1f, stiffness = stiff(420))
private fun <T> snappy() = spring<T>(dampingRatio = 0.86f, stiffness = stiff(260))
private fun <T> drop() = spring<T>(dampingRatio = 0.62f, stiffness = stiff(520))
private fun <T> puff() = spring<T>(dampingRatio = 0.72f, stiffness = stiff(640))
private fun stiff(responseMs: Int): Float { val w = 2 * PI / (responseMs / 1000.0); return (w * w).toFloat() }

@Composable
private fun T(
    text: String, size: TextUnit = 13.sp, color: Color = LocalPal.current.fg, weight: Int = 400,
    mono: Boolean = false, tracking: TextUnit = 0.sp, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE,
) = BasicText(
    text, modifier,
    style = TextStyle(color = color, fontSize = size, fontFamily = if (mono) GeistMono else Geist, fontWeight = FontWeight(weight), letterSpacing = tracking),
    maxLines = maxLines, overflow = TextOverflow.Ellipsis,
)

@Composable
private fun Pill(
    label: String,
    primary: Boolean = false,
    soft: Boolean = false,
    modifier: Modifier = Modifier,
    tight: Boolean = false,
    roundedRect: Boolean = false,
    onClick: () -> Unit,
) {
    val p = LocalPal.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, snappy(), label = "press")
    val shape = if (roundedRect) RoundedCornerShape(12.dp) else RoundedCornerShape(50)
    Box(
        modifier
            .graphicsLayer { scaleX = s; scaleY = s }
            .clip(shape)
            .then(
                when {
                    primary -> Modifier.background(p.fg)
                    soft -> Modifier.background(p.g2)
                    else -> Modifier.border(1.dp, p.g2, shape)
                }
            )
            .clickable(src, null, onClick = onClick)
            .padding(horizontal = if (tight) 8.dp else 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { T(label, 14.sp, if (primary) p.bg else p.fg, 500, maxLines = 1) }
}

// ------------------------------------------------------------------ predictive back

/**
 * Predictive back for in-app screens: while the user swipes, the screen shrinks a little, leans toward
 * the edge they swipe from and fades (Android's own back preview), so they see where back goes before
 * letting go. Release runs [onBack]; cancel springs it back.
 */
private class BackPeek(val progress: Animatable<Float, *>, var edge: Int)

@Composable
private fun rememberBackPeek(enabled: Boolean, onBack: () -> Unit): BackPeek {
    val peek = remember { BackPeek(Animatable(0f), 0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // each time the screen comes back, start from rest
    LaunchedEffect(enabled) { if (enabled) peek.progress.snapTo(0f) }
    androidx.activity.compose.PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { e -> peek.edge = e.swipeEdge; peek.progress.snapTo(e.progress) }
            onBack()
        } catch (c: kotlin.coroutines.cancellation.CancellationException) {
            scope.launch { peek.progress.animateTo(0f, settle()) }
            throw c
        }
    }
    return peek
}

private fun Modifier.backPeek(p: BackPeek): Modifier = graphicsLayer {
    val k = p.progress.value
    if (k > 0f) {
        val s = 1f - 0.08f * k
        scaleX = s; scaleY = s
        // lean toward the swiped edge (EDGE_LEFT = 0 -> right, EDGE_RIGHT = 1 -> left)
        translationX = (if (p.edge == 0) 1 else -1) * 24.dp.toPx() * k
        alpha = 1f - 0.3f * k
        clip = true
        shape = RoundedCornerShape(28.dp * k)
    }
}

// ------------------------------------------------------------------ routes

private sealed interface Route {
    data object Home : Route
    data object Pick : Route
    data class Request(val t: Transfer) : Route
    data class Xfer(val t: Transfer) : Route
    data class Done(val t: Transfer) : Route
}

private val dismissed = mutableStateListOf<Long>()
/** Transfers sent to the background (Hide, or back): they keep running; home shows them as chips. */
private val hidden = mutableStateListOf<Long>()
private var activeShare by mutableStateOf<Long?>(null)
private var appsOpen by mutableStateOf(false)
private var historyOpen by mutableStateOf(false)
private var updatePopup by mutableStateOf(false)
private val finished = setOf(TState.Done, TState.Failed, TState.Declined, TState.Cancelled)

private fun route(): Route {
    Drift.transfers.firstOrNull { it.state == TState.Request }?.let { return Route.Request(it) }
    val active = Drift.transfers.filter { (it.state == TState.Waiting || it.state == TState.Xfer) && it.share !in hidden }
    active.firstOrNull { it.share == activeShare }?.let { return Route.Xfer(it) }
    active.firstOrNull()?.let { return Route.Xfer(it) }
    if (Drift.outbox != null) return Route.Pick
    Drift.transfers.firstOrNull()?.takeIf { it.state in finished && it.share !in dismissed }?.let { return Route.Done(it) }
    return Route.Home
}

// ------------------------------------------------------------------ the app

@Composable
fun DriftUi() {
    val dark = isSystemInDarkTheme()
    val base = if (dark) DarkPal else LightPal
    var settings by remember { mutableStateOf(false) }
    var trustedOpen by remember { mutableStateOf(false) }
    val r = route()
    LaunchedEffect(r) {
        if (r == Route.Home && Drift.visible) {
            kotlinx.coroutines.delay(250)
            Drift.reannounce()
        }
    }

    val qrAppCtx = LocalContext.current.applicationContext
    LaunchedEffect(Drift.outbox) {
        if (Drift.outbox != null && Qr.hosting) {
            Qr.stopHosting(qrAppCtx)
        }
    }

    BackHandler(enabled = Qr.scanning) { Qr.scanning = false }
    // back from picking a device cancels it; back from a transfer hides it (it keeps going);
    // back from a finished transfer dismisses it
    val panelPeek = rememberBackPeek(!settings && (r == Route.Pick || r is Route.Done || r is Route.Xfer)) {
        when (r) {
            Route.Pick -> { Drift.outbox = null; Drift.scan(false); Qr.releaseJoin(qrAppCtx) }
            is Route.Xfer -> hidden += r.t.share
            is Route.Done -> { dismissed += r.t.share; Drift.reannounce() }
            else -> {}
        }
    }
    // Done: the ink floods the screen and the UI on top inverts with it (as on the desktop).
    // Not in dark mode: flooding a black screen white is painful, so it stays dark there.
    val flood by animateFloatAsState(if (r is Route.Done && r.t.state == TState.Done && !dark) 1f else 0f, settle(), label = "flood")
    val inv = if (dark) LightPal else DarkPal
    val p = Palette(
        lerp(base.bg, inv.bg, flood), lerp(base.fg, inv.fg, flood),
        lerp(base.g1, inv.g1, flood), lerp(base.g2, inv.g2, flood),
    )
    var stageY by remember { mutableFloatStateOf(Float.NaN) }
    // status/navigation bar icons follow the ink: dark icons whenever the screen is light
    val view = androidx.compose.ui.platform.LocalView.current
    val lightBars = if (dark) flood > 0.5f else flood < 0.5f
    androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
    }
    CompositionLocalProvider(LocalPal provides p) {
        Box(Modifier.fillMaxSize().background(base.bg)) {
            // the stage is the whole screen, behind everything (the puff goes edge to edge)
            Stage(r, dark, base, stageY, Modifier.fillMaxSize())
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    T("𝐃𝐑𝐈𝐅𝐓 𝐗", 17.sp, weight = 600, tracking = 0.05.em)
                    // Blitz unlocked for this transfer: a small bolt pops in beside the wordmark
                    if (r is Route.Xfer && r.t.share in Blitz.unlocked) {
                        Spacer(Modifier.width(6.dp))
                        BlitzMark(r.t.share, p.fg, Modifier.size(width = 10.dp, height = 14.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    StatusLine(r)
                    T(if (settings) "Close" else "Settings", 13.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { settings = !settings }.padding(8.dp))
                }
                if (r == Route.Home && Updater.showBanner) UpdateBar { updatePopup = true }
                Box(Modifier.fillMaxWidth().weight(1f).onGloballyPositioned { c ->
                    stageY = c.positionInRoot().y + c.size.height / 2f
                }) {
                    if (r == Route.Home && Qr.hosting) {
                        QrDisplayOverlay(Modifier.align(Alignment.Center))
                    } else if (r == Route.Home) {
                        // just above the device name, where a thumb reaches
                        Row(
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            QrCircleButton(
                                label = "QR Code",
                                onClick = { Qr.startHosting(qrAppCtx) },
                            ) { color -> QrIcon(color, Modifier.size(22.dp)) }
                            QrCircleButton(
                                label = "Scan QR",
                                onClick = {
                                    val box = Drift.outbox
                                    if (box == null || box.uris.isEmpty()) {
                                        Drift.notice = Notice("Pick files first", "Choose the files you want to send, then scan the receiver's QR code.", lasting = false)
                                    } else {
                                        Qr.scanning = true
                                    }
                                },
                            ) { color -> ScanFrameIcon(color, Modifier.size(22.dp)) }
                        }
                    }
                }
                AnimatedContent(
                    targetState = r,
                    contentKey = { it::class },
                    transitionSpec = {
                        (fadeIn(tween(250)) + slideInVertically(settle()) { 40 }) togetherWith (fadeOut(tween(200)) + slideOutVertically(tween(200)) { -20 })
                    },
                    label = "panel",
                ) { Box(Modifier.backPeek(panelPeek)) { Panel(it) } }
            }
            val sheetPeek = rememberBackPeek(settings && !trustedOpen) { settings = false }
            val appsPeek = rememberBackPeek(appsOpen) { appsOpen = false }
            val historyPeek = rememberBackPeek(historyOpen) { historyOpen = false }
            val updatePeek = rememberBackPeek(updatePopup) { updatePopup = false }
            AnimatedVisibility(settings, enter = fadeIn(tween(250)) + slideInVertically(settle()) { 60 }, exit = fadeOut(tween(200))) {
                Box(Modifier.backPeek(sheetPeek)) { SettingsSheet({ settings = false }) { trustedOpen = it } }
            }
            AnimatedVisibility(appsOpen, enter = fadeIn(tween(250)) + slideInVertically(settle()) { 60 }, exit = fadeOut(tween(200))) {
                Box(Modifier.backPeek(appsPeek)) { AppsSheet { appsOpen = false } }
            }
            AnimatedVisibility(historyOpen, enter = fadeIn(tween(250)) + slideInVertically(settle()) { 60 }, exit = fadeOut(tween(200))) {
                Box(Modifier.backPeek(historyPeek)) { HistorySheet { historyOpen = false } }
            }
            AnimatedVisibility(updatePopup && Updater.info != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
                Box(Modifier.backPeek(updatePeek)) { UpdateSheet { updatePopup = false } }
            }
            NoticeCard()
            if (Qr.scanning) {
                QrScannerOverlay(
                    onScanned = { text ->
                        val ctx = view.context.applicationContext
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Qr.onScanned(ctx, text)
                        }
                    },
                    onClose = { Qr.scanning = false },
                )
            }
        }
    }
}

@Composable
private fun Stage(r: Route, dark: Boolean, base: Palette, cy: Float, modifier: Modifier) {
    val reduced = remember { false }
    val t = when (r) { is Route.Request -> r.t; is Route.Xfer -> r.t; is Route.Done -> r.t; else -> null }
    // as on the desktop (StageModel.Pose): the centre drop only at home and while choosing a device
    val core by animateFloatAsState(if (r == Route.Home || r == Route.Pick) 1f else 0f, settle(), label = "core")
    // as on the desktop: full ripples while idle and visible, half while picking a device
    val sonar by animateFloatAsState(if (r == Route.Home && Drift.visible) 1f else if (r == Route.Pick) 0.5f else 0f, settle(), label = "sonar")
    val peer by animateFloatAsState(if (r is Route.Request || r is Route.Xfer) 1f else 0f, drop(), label = "peer")
    val ring by animateFloatAsState(if (r is Route.Xfer && r.t.state == TState.Xfer) 1f else 0f, settle(), label = "ring")
    val prog by animateFloatAsState(t?.progress ?: 0f, settle(), label = "progress")
    val puffK by animateFloatAsState(if (r is Route.Done && r.t.state == TState.Done && !dark) 1f else 0f, puff(), label = "puff")
    val nodes = mutableListOf<Float>()
    for (d in Drift.devices) key(d.id) {
        val a = remember { Animatable(0f) }
        LaunchedEffect(r == Route.Pick) { a.animateTo(if (r == Route.Pick) 1f else 0f, drop()) }
        nodes += a.value
    }
    val m = StageModel(core, sonar, nodes, peer, ring, prog, puffK, reduced, cy, t?.bps ?: 0f, idle = r == Route.Home)
    Box(modifier) {
        when (Drift.look) {
            Look.Ink -> InkStage(m, dark, Modifier.fillMaxSize())
            Look.Monolith -> MonolithStage(m, base, Modifier.fillMaxSize())
            Look.Field -> FieldStage(m, base, Modifier.fillMaxSize())
        }
        StageLabels(r, m, t?.peer, base)
    }
}

/**
 * What the desktop puts on its stage (MainWindow: Pct, DrawPeerName, the device buttons): the
 * percentage inside the ring, the other device's name beside its drop, and each nearby device's name
 * under its drop, which is what you tap to send.
 */
@Composable
private fun StageLabels(r: Route, m: StageModel, peerName: String?, base: Palette) {
    val time by rememberTime()
    val density = LocalDensity.current
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val cx = maxWidth / 2
        val cy = with(density) { (if (m.cy.isNaN()) constraints.maxHeight / 2f else m.cy).toDp() }
        fun Modifier.at(x: androidx.compose.ui.unit.Dp, y: androidx.compose.ui.unit.Dp) =
            offset { androidx.compose.ui.unit.IntOffset(x.roundToPx(), y.roundToPx()) }
        // Blitz: seven quick taps on the ring (no ripple, no hint: it's an easter egg)
        if (r is Route.Xfer && r.t.state == TState.Xfer) {
            val share = r.t.share
            Box(
                Modifier.at(cx - 90.dp, cy - 90.dp).size(180.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { Blitz.tap(share) },
            )
        }

        // percentage inside the ring, fading as the ring swallows it (not on Field)
        if (m.ring > 0.01f && Drift.look != Look.Field) {
            val p = m.progress.coerceIn(0f, 1f)
            val a = ((1 - (p - 0.3f) * 3.2f).coerceIn(0f, 1f)) * m.ring.coerceIn(0f, 1f)
            if (a > 0.01f) Box(Modifier.at(0.dp, cy - 10.dp).width(maxWidth).height(20.dp).graphicsLayer { alpha = a }, contentAlignment = Alignment.Center) {
                T("${kotlin.math.floor(p * 100).toInt()}%", 13.sp, base.fg, mono = true, tracking = 0.04.em)
            }
        }
        // the other device's name, right of its drop, riding Ink's bob
        if (m.peer > 0.01f && m.puff < 0.01f && !peerName.isNullOrEmpty()) {
            val bob = if (Drift.look == Look.Ink && !m.reduced) (2.2f * kotlin.math.sin(time * 1.3f + 0.4f)).dp else 0.dp
            Box(Modifier.at(cx + 22.dp, cy - StageGeo.PEER.dp - 10.dp + bob).height(20.dp).graphicsLayer { alpha = m.peer.coerceIn(0f, 1f) }, contentAlignment = Alignment.CenterStart) {
                T(peerName, 12.sp, base.g1, weight = 500, maxLines = 1)
            }
        }
        // nearby devices: the label arrives once the drop has pinched off and settled; tap to send
        if (r == Route.Pick) Drift.devices.forEachIndexed { i, d ->
            val k = m.nodes.getOrNull(i) ?: return@forEachIndexed
            val o = StageGeo.node(i)
            val a = ((k - 0.8f) / 0.2f).coerceIn(0f, 1f) * k.coerceIn(0f, 1f)
            key(d.id) {
                Column(
                    Modifier.at(cx + o.x.dp - 60.dp, cy + o.y.dp - 22.dp).width(120.dp).height(78.dp)
                        .graphicsLayer { alpha = a }
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = a > 0.5f) { Drift.send(d); Drift.scan(false) }
                        .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    T(d.name, 12.sp, base.fg, weight = 500, maxLines = 1)
                    // Link details adds whether it runs Drift, as on the desktop
                    val kind = d.kind + if (Drift.linkDetails && d.drift) " · drift" else ""
                    if (kind.isNotEmpty()) T(kind.uppercase(), 10.5.sp, base.g1, mono = true, tracking = 0.04.em, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Panel(r: Route) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 80.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (r) {
            Route.Home -> Home()
            Route.Pick -> Pick()
            is Route.Request -> Request(r.t)
            is Route.Xfer -> Xfer(r.t)
            is Route.Done -> Done(r.t)
        }
    }
}

@Composable
private fun Home() {
    val p = LocalPal.current
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { Drift.outbox = Outbox(uris, null, kinds = uris.map { "file" }); Drift.scan(true) }
    }
    // the system's own gallery grid: photos and videos with thumbnails, tick as many as you like
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) { Drift.outbox = Outbox(uris, null, kinds = uris.map { "media" }); Drift.scan(true) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        Drift.readTree(tree) { uris, names ->
            if (uris.isEmpty()) {
                Drift.notice = Notice("Empty folder", "That folder has no files to send.")
            } else {
                Drift.outbox = Outbox(uris, null, names, kinds = uris.map { "folder" })
                Drift.scan(true)
            }
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Drift.visibility) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    Running()
    T(Drift.name, 28.sp, weight = 600, tracking = (-0.03).em, maxLines = 1)
    val line = when (Drift.visibility) {
        Visibility.Hidden -> "Hidden"
        Visibility.Always -> "Visible to everyone nearby"
        Visibility.Trusted -> "Visible to trusted devices only"
        Visibility.TenMinutes -> {
            val left = ((Drift.visibleUntil - now) / 1000).coerceAtLeast(0)
            "Visible to everyone · %d:%02d".format(left / 60, left % 60)
        }
    }
    T(line, 13.sp, p.g1, mono = Drift.visibility == Visibility.TenMinutes)
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val next = when (Drift.visibility) { Visibility.TenMinutes -> Visibility.Always; Visibility.Always -> Visibility.Trusted; Visibility.Trusted -> Visibility.Hidden; Visibility.Hidden -> Visibility.TenMinutes }
        val w = Modifier.width(96.dp)
        Pill(when (Drift.visibility) { Visibility.TenMinutes -> "10 min"; Visibility.Always -> "Always"; Visibility.Trusted -> "Trusted"; Visibility.Hidden -> "Hidden" }, modifier = w) { Drift.show(next) }
        Pill("Media", modifier = w) { pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        Pill("Apps", modifier = w) { appsOpen = true }
    }
    Spacer(Modifier.height(2.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val w = Modifier.width(96.dp)
        HistoryLink(w)
        Pill("Files", modifier = w) { pickFiles.launch(arrayOf("*/*")) }
        Pill("Folder", soft = true, modifier = w) { pickFolder.launch(null) }
    }
}

/** Hidden transfers that are still going, as chips (the desktop's dock); tap one to open it. */
@Composable
private fun Running() {
    val running = Drift.transfers.filter { it.share in hidden && (it.state == TState.Waiting || it.state == TState.Xfer) }
    if (running.isEmpty()) return
    Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in running.take(2)) {
            val what = if (t.state == TState.Waiting) "waiting" else "${kotlin.math.floor(t.progress * 100).toInt()}%"
            Pill("${if (t.title.length > 18) t.title.take(17) + "…" else t.title} · $what", tight = true) { hidden -= t.share }
        }
        if (running.size > 2) Pill("+${running.size - 2}", tight = true) { hidden -= running[2].share }
    }
}

@Composable
private fun Pick() {
    val p = LocalPal.current
    val appCtx = LocalContext.current.applicationContext
    Drift.outbox ?: return
    Running()
    // as on the desktop: the devices are drops on the stage, named under each one; tap one to send
    T("Send ${Drift.outboxTitle()}", 22.sp, weight = 600, tracking = (-0.02).em, maxLines = 1)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        T(if (Drift.devices.isEmpty()) "Looking for nearby devices…" else "Choose a device", 13.sp, p.g1, modifier = Modifier.weight(1f))
        Pill("Scan QR", tight = true) { Qr.scanning = true }
    }
    // more files/folders while choosing a device: they join the ones already chosen
    val moreFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val box = Drift.outbox
        if (uris.isNotEmpty() && box != null && box.text == null) Drift.outbox = box.plus(uris, moreKinds = uris.map { "file" })
    }
    val moreFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        Drift.readTree(tree) { uris, names ->
            val box = Drift.outbox
            if (uris.isNotEmpty() && box != null && box.text == null) Drift.outbox = box.plus(uris, names, moreKinds = uris.map { "folder" })
        }
    }
    val moreMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        val box = Drift.outbox
        if (uris.isNotEmpty() && box != null && box.text == null) Drift.outbox = box.plus(uris, moreKinds = uris.map { "media" })
    }
    Spacer(Modifier.height(10.dp))
    // the same two rows as Home, so nothing moves or disappears once you've picked something
    val w = Modifier.width(96.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Cancel", modifier = w) { Drift.outbox = null; Drift.scan(false); Qr.releaseJoin(appCtx) }
        if (Drift.outbox?.text == null) {
            Pill("Add media", modifier = w, tight = true) { moreMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            Pill("Add apps", modifier = w, tight = true) { appsOpen = true }
        }
    }
    Spacer(Modifier.height(2.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HistoryLink(w)
        if (Drift.outbox?.text == null) {
            Pill("Add files", modifier = w, tight = true) { moreFiles.launch(arrayOf("*/*")) }
            Pill("Add folder", modifier = w, tight = true) { moreFolder.launch(null) }
        }
    }
}

/** A quiet text link, not a pill, so it isn't mistaken for the buttons that choose what to send. Centred in its slot so it lines up with the button above it. */
@Composable
private fun HistoryLink(slot: Modifier) {
    val p = LocalPal.current
    Box(slot.clip(RoundedCornerShape(50)).clickable { historyOpen = true }.padding(vertical = 11.dp), contentAlignment = Alignment.Center) {
        T("History ›", 14.sp, p.g1, weight = 500)
    }
}

/** The code: digits focus in one after another with a small rise, then keep floating. */
@Composable
private fun Code(pin: String) {
    val time by rememberTime()
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        pin.forEachIndexed { i, c ->
            val a = remember(pin) { Animatable(0f) }
            LaunchedEffect(pin) { delay(90L * i); a.animateTo(1f, drop()) }
            val k = a.value
            T(
                c.toString(), 56.sp, weight = 600, tracking = (-0.02).em,
                modifier = Modifier
                    .graphicsLayer {
                        alpha = k.coerceIn(0f, 1f)
                        translationY = (1 - k) * 18.dp.toPx() + kotlin.math.sin(time * 1.3f + i * 1.7f) * 1.6.dp.toPx() * k
                        rotationZ = kotlin.math.sin(time * 0.9f + i * 2.1f) * 1.2f * k
                    }
                    .blur(((1 - k).coerceIn(0f, 1f) * 10).dp),
            )
        }
    }
}

@Composable
private fun Request(t: Transfer) {
    val p = LocalPal.current
    T(if (t.drift) "${t.peer} · Drift" else t.peer, 13.sp, p.g1, maxLines = 1)
    t.pin?.let { Code(it) }
    T("wants to share ${t.phrase}", 17.sp, weight = 500, maxLines = 2)
    if (t.total > 0) T(size(t.total), 13.sp, p.g1, mono = true)
    Spacer(Modifier.height(14.dp))
    // three choices share the row evenly (a phone is too narrow for three natural-width pills)
    val three = t.drift && !t.trusted
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val w = if (three) Modifier.weight(1f) else Modifier
        Pill("Decline", modifier = w, tight = three) { Drift.respond(t, false) }
        if (three) Pill("Always accept", modifier = Modifier.weight(1.6f), tight = true) { Drift.respond(t, true, always = true) }
        Pill("Accept", primary = true, modifier = w, tight = three) { Drift.respond(t, true) }
    }
}

@Composable
private fun Xfer(t: Transfer) {
    val p = LocalPal.current
    val active = Drift.transfers.filter { it.state == TState.Waiting || it.state == TState.Xfer }
    if (active.size > 1) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (a in active) {
                val label = "${if (a.incoming) "↓" else "↑"} ${a.peer} · ${if (a.state == TState.Waiting) "waiting" else "${(a.progress * 100).toInt()}%"}"
                Pill(label, primary = a.share == t.share, tight = true) { activeShare = a.share }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
    if (t.state == TState.Waiting) {
        T("Waiting for ${t.peer}", 13.sp, p.g1, maxLines = 1)
        t.pin?.let { Code(it) }
        T("to accept ${t.phrase}", 17.sp, weight = 500, maxLines = 2)
    } else {
        T(t.title, 22.sp, weight = 600, tracking = (-0.02).em, maxLines = 1)
        val pct = kotlin.math.floor(t.progress * 100).toInt()
        val remaining = (t.total - t.done).coerceAtLeast(0)
        val eta = if (t.bps > 1f && remaining > 0) {
            val sec = (remaining / t.bps).toLong().coerceAtLeast(0)
            val text = when {
                sec < 60 -> "${sec}s"
                sec < 3600 -> "${sec / 60}m ${sec % 60}s"
                else -> "${sec / 3600}h ${sec / 60 % 60}m"
            }
            " · ~$text left"
        } else ""
        val sp = if (t.bps > 1f) " · ${rate(t.bps)}" else ""
        T("${mb(t.done)} of ${mb(t.total)} · $pct%$sp$eta", 13.sp, p.g1)
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Hide") { hidden += t.share }
        Pill("Cancel") { Drift.cancel(t) }
        if (t.share in Blitz.unlocked && t.state == TState.Xfer) {
            val ctx = LocalContext.current
            Pill("Blitz", primary = true) { Blitz.run(ctx, t) }
        }
    }
}

@Composable
private fun Done(t: Transfer) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val head = when (t.state) {
        TState.Done -> if (t.incoming) "Received" else "Sent"
        TState.Declined -> if (t.incoming) "Declined" else "${t.peer} declined"
        TState.Cancelled -> "Cancelled"
        else -> "Didn't go through"
    }
    T((if (t.incoming) "From " else "To ") + t.peer, 13.sp, p.g1, maxLines = 1)
    T(head, 28.sp, weight = 600, tracking = (-0.03).em)
    T(if (t.state == TState.Done && t.incoming && t.files.isNotEmpty()) "${t.title} · ${Drift.saveLabel}" else t.text ?: t.title, 13.sp, p.g1, maxLines = 3)
    if ((t.state == TState.Failed || t.state == TState.Cancelled) && t.files.isNotEmpty()) FileResults(t)
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Done") { dismissed += t.share; Drift.reannounce() }
        val again = t.sent
        val res = t.results()
        val rest = if (again != null && res.size == again.uris.size && res.any { it == FileResult.OK } && res.any { it != FileResult.OK }) {
            val left = res.indices.filter { res[it] != FileResult.OK }
            Outbox(
                left.map { again.uris[it] }, null,
                left.map { again.names.getOrNull(it) ?: "" },
                left.map { again.kinds.getOrNull(it) ?: "file" },
            )
        } else null
        if (rest != null && !t.incoming && (t.state == TState.Failed || t.state == TState.Cancelled))
            Pill("Send the rest", primary = true, tight = true) { dismissed += t.share; Drift.outbox = rest; Drift.scan(true) }
        if (t.state == TState.Failed && !t.incoming && again != null)
            Pill("Try again", primary = rest == null, tight = rest != null) { dismissed += t.share; Drift.outbox = again; Drift.scan(true) }
        if (t.state == TState.Failed) Pill("Log", tight = true) { Drift.shareLog(ctx) }
        if (t.state == TState.Done && t.incoming) {
            val text = t.text
            when {
                text != null && t.textKind == "url" && (text.startsWith("https://") || text.startsWith("http://")) -> {
                    Pill("Copy") { copy(ctx, text) }
                    Pill("Open", primary = true) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text))) } }
                }
                text != null -> Pill("Copy", primary = true) { copy(ctx, text) }
                else -> {
                    val uris = t.savedUris.filter { it != Uri.EMPTY }
                    val paths = t.savedPaths.filter { it.isNotBlank() }
                    if (uris.size == 1) Pill("Open", primary = true) { open(ctx, uris[0]) }
                    else if (paths.size == 1 && uris.isEmpty()) {
                        val u = fileUriFor(ctx, paths[0])
                        if (u != null) Pill("Open", primary = true) { openSavedUri(ctx, u, File(paths[0]).name) }
                        else Pill("Show", primary = true) { Drift.openSavedLocation(ctx, t) }
                    } else Pill("Show", primary = true) { Drift.openSavedLocation(ctx, t) }
                }
            }
        }
    }
}

private fun copy(ctx: Context, s: String) =
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Drift", s))

private fun open(ctx: Context, uri: Uri) {
    val type = ctx.contentResolver.getType(uri)
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

fun size(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

private fun rate(bps: Float) = if (bps >= 1e6f) "%.0f MB/s".format(bps / 1e6f) else "%.0f KB/s".format(bps / 1e3f)

// ------------------------------------------------------------------ settings

@Composable
private fun SettingsSheet(close: () -> Unit, onPage: (Boolean) -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var page by remember { mutableStateOf("main") }
    var savingFolderOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<TrustedDevice?>(null) }
    LaunchedEffect(page) { onPage(page != "main") }
    val pagePeek = rememberBackPeek(page != "main") { page = "main" }
    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().background(p.bg).backPeek(pagePeek).systemBarsPadding().imePadding()
            .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 20.dp, end = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // its own bar, matching the main one, so Close stays where Settings was
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            T(if (page == "main") "Settings" else "Trusted devices", 17.sp, weight = 600, tracking = (-0.02).em,
                modifier = if (page == "main") Modifier else Modifier.clip(RoundedCornerShape(8.dp)).clickable { page = "main" })
            Spacer(Modifier.weight(1f))
            T(if (page == "main") "Close" else "Back", 13.sp, p.g1,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { if (page == "main") close() else page = "main" }.padding(8.dp))
        }
        if (page == "main") {
            NameSetting()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T("Look", 13.sp, p.g1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in Look.entries) Pill(l.name, primary = Drift.look == l, modifier = Modifier.weight(1f), tight = true) { Drift.useLook(l) }
                }
            }
            Setting("Saving to", Drift.saveLabel, null, chevron = true) { savingFolderOpen = true }
            if (!Drift.allFilesAccess) {
                Setting("Storage access", "Allow root DriftX", "Lets DriftX save directly to /storage/emulated/0/DriftX instead of Download/DriftX.", chevron = true) {
                    Drift.requestAllFilesAccess()
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T("Connection", 13.sp, p.g1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in Mode.entries)
                        Pill(m.label, primary = Drift.mode == m, modifier = Modifier.weight(1f), tight = true) { Drift.useMode(m) }
                }
                T(Drift.mode.note + ". If the other device is set differently, the safer one is used.", 12.sp, p.g1)
                T("If file exists", 13.sp, p.g1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((mode, label) in listOf("rename" to "Rename", "overwrite" to "Overwrite", "skip" to "Skip"))
                        Pill(label, primary = Drift.collisionMode == mode, modifier = Modifier.weight(1f), tight = true) { Drift.useCollisionMode(mode) }
                }
            }

            Setting("Link details", if (Drift.linkDetails) "On" else "Off", "Shows how each transfer travels: Bluetooth, Wi-Fi Direct or your network.") {
                Drift.showLinkDetails(!Drift.linkDetails)
            }
            Setting("Wi-Fi Direct", "Reset pairing", "If a PC's direct link stops connecting. Your phone asks once more next time.") {
                P2p.resetPairing(ctx)
                Drift.notice = Notice("Wi-Fi Direct reset", "The next PC that connects asks you once.")
            }
            Setting("Trusted devices", if (Drift.trusted.isEmpty()) "None paired" else "${Drift.trusted.size} paired", null, chevron = true) { page = "trusted" }
            // Manual check: Found opens release notes; UpToDate / Error use the same notice strip as other settings.
            var wantCheckResult by remember { mutableStateOf(false) }
            LaunchedEffect(Updater.outcome, Updater.checking) {
                if (!wantCheckResult || Updater.checking) return@LaunchedEffect
                when (Updater.outcome) {
                    Updater.Outcome.Found -> {
                        wantCheckResult = false
                        updatePopup = true
                    }
                    Updater.Outcome.UpToDate -> {
                        wantCheckResult = false
                        Drift.notice = Notice("You're up to date", "DriftX v${Updater.current} is the latest release.")
                    }
                    Updater.Outcome.Error -> {
                        wantCheckResult = false
                        Drift.notice = Notice("Couldn't check for updates", "Check that you're online and try again.")
                    }
                    null -> { }
                }
            }
            Setting("Updates", updateCheckLabel(), null, chevron = true) {
                wantCheckResult = true
                Updater.check(true)
            }
            val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
            Column(Modifier.padding(top = 6.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T("DriftX $version", 12.sp, p.g1, mono = true, tracking = 0.04.em)
                    T("  ·  ", 12.sp, p.g2)
                    T("Share log", 12.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Drift.shareLog(ctx) }.padding(vertical = 6.dp))
                }
                T("DriftX by IaemTary  ·  based on Drift by dan-el-7", 12.sp, p.g2)
            }
        } else {
            if (Drift.trusted.isEmpty()) T("None yet", 17.sp, weight = 500)
            for (d in Drift.trusted) key(d.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T(Drift.trustedAliasMap[d.id] ?: d.name, 17.sp, weight = 500, maxLines = 1)
                        T(d.id.uppercase(), 11.sp, p.g1, mono = true, tracking = 0.06.em)
                    }
                    Pill("Rename", tight = true) { renaming = d }
                    Spacer(Modifier.width(6.dp))
                    Pill("Remove", tight = true) { Drift.untrust(d.id) }
                }
            }
        }
    }
    if (savingFolderOpen) {
        SavingFolderDialog(onDismiss = { savingFolderOpen = false })
    }
    renaming?.let { d ->
        TrustedRenameDialog(d, onDismiss = { renaming = null })
    }
    }
}

private fun Modifier.dashedBorder(color: Color, width: Dp = 1.dp, dash: Dp = 10.dp, gap: Dp = 7.dp) = drawBehind {
    val r = size.height / 2f
    val path = androidx.compose.ui.graphics.Path().apply {
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                0f, 0f, size.width, size.height,
                androidx.compose.ui.geometry.CornerRadius(r, r),
            )
        )
    }
    drawPath(
        path,
        color,
        style = Stroke(
            width = width.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(dash.toPx(), gap.toPx())),
        ),
    )
}

@Composable
private fun SavingFolderDialog(onDismiss: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runCatching { Drift.addCustomFolder(uri) }
    }
    BackHandler(enabled = true) { onDismiss() }

    val count = Drift.customFolders.size
    val remaining = (4 - count).coerceAtLeast(0)
    var showMaxReached by remember(count) { mutableStateOf(true) }
    LaunchedEffect(count) {
        if (count >= 4) {
            showMaxReached = true
            delay(2000)
            showMaxReached = false
        } else {
            showMaxReached = true
        }
    }
    val maxAlpha by animateFloatAsState(
        targetValue = if (count >= 4 && !showMaxReached) 0f else 1f,
        animationSpec = tween(400),
        label = "maxAlpha",
    )

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
            .systemBarsPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                .background(p.fg.copy(alpha = 0.035f).compositeOver(p.bg))
                .border(1.dp, p.g2.copy(alpha = 0.7f), RoundedCornerShape(28.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            T("Saving Folder", 21.sp, p.fg, weight = 600, tracking = (-0.02).em)
            val presets = listOf(
                "DriftX" to if (Drift.allFilesAccess) "DriftX" else "Download/DriftX",
                "Download" to "Download",
                "Quick Share" to "Download/Quick Share",
            )
            for ((key, label) in presets) {
                val selected = Drift.saveTree == null && Drift.savePreset == key
                Box(
                    Modifier.fillMaxWidth().height(50.dp)
                        .clip(RoundedCornerShape(50))
                        .then(
                            if (selected) Modifier.background(p.fg)
                            else Modifier.border(1.dp, p.g2, RoundedCornerShape(12.dp))
                        )
                        .clickable { Drift.savePresetTo(key) },
                    contentAlignment = Alignment.Center,
                ) {
                    T(label, 15.sp, if (selected) p.bg else p.fg, weight = 500, maxLines = 1)
                }
            }
            Spacer(Modifier.height(4.dp))
            T("Custom Folder", 21.sp, p.fg, weight = 600, tracking = (-0.02).em)
            T(
                if (count >= 4) "max reached" else "max = $remaining",
                12.5.sp, p.g1, weight = 500,
                modifier = Modifier.graphicsLayer { alpha = maxAlpha },
            )
            if (count < 4) {
                Box(
                    Modifier.fillMaxWidth().height(50.dp)
                        .clip(RoundedCornerShape(50))
                        .then(Modifier.dashedBorder(p.g2, 1.dp, 10.dp, 7.dp))
                        .clickable { pickFolder.launch(null) },
                    contentAlignment = Alignment.Center,
                ) {
                    T("Add location", 15.sp, p.fg, weight = 500, maxLines = 1)
                }
            }
            for (cf in Drift.customFolders) {
                val selected = Drift.saveTree?.toString() == cf.uri
                Box(
                    Modifier.fillMaxWidth().height(50.dp)
                        .clip(RoundedCornerShape(50))
                        .then(
                            if (selected) Modifier.background(p.fg)
                            else Modifier.border(1.dp, p.g2, RoundedCornerShape(12.dp))
                        )
                        .clickable { Drift.selectCustomFolder(cf.uri) },
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        cf.label, 15.sp, if (selected) p.bg else p.fg,
                        weight = 500, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 44.dp),
                    )
                    Box(
                        Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).size(36.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable { Drift.removeCustomFolder(cf.uri) },
                        contentAlignment = Alignment.Center,
                    ) {
                        CloseIcon(if (selected) p.bg else p.g1, Modifier.size(12.dp))
                    }
                }
            }
        }
    }
}

/** Edited in place, like the desktop; blank goes back to the phone's own name. */
@Composable
private fun NameSetting() {
    val p = LocalPal.current
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(Drift.name) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        T("Device name", 13.sp, p.g1)
        BasicTextField(
            text, { text = it.take(40) },
            singleLine = true,
            textStyle = TextStyle(color = p.fg, fontSize = 17.sp, fontFamily = Geist, fontWeight = FontWeight(500)),
            cursorBrush = SolidColor(p.fg),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { Drift.rename(text); text = Drift.name; focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth(),
        )
        T("Phones and PCs see “${Drift.name}”.", 12.sp, p.g1)
    }
}

/** Top right, as on the desktop: visibility, or the live link while something is moving. */
@Composable
private fun StatusLine(r: Route) {
    val p = LocalPal.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    // as on the desktop (MainWindow Meta): the link and its speed while moving (Link details swaps in
    // the precise name), the code while waiting, link details after, visibility otherwise
    val t = when (r) { is Route.Xfer -> r.t; is Route.Request -> r.t; is Route.Done -> r.t; else -> null }
    val text = when {
        t != null && t.state == TState.Xfer ->
            "${if (Drift.linkDetails) linkDetail(t.medium) else linkName(t.medium)} · ${statusRate(t.bps)}"
        t != null && t.state in setOf(TState.Waiting, TState.Request) && t.pin != null -> "code ${t.pin}"
        t != null && t.state in setOf(TState.Waiting, TState.Request) -> "waiting"
        r is Route.Done && t != null && t.state == TState.Done && Drift.linkDetails && (t.medium ?: "bluetooth") != "bluetooth" -> linkDetail(t.medium)
        r is Route.Done -> ""
        r == Route.Pick -> "looking"
        Drift.visibility == Visibility.Hidden -> "hidden"
        Drift.visibility == Visibility.Always -> "visible"
        else -> {
            val left = ((Drift.visibleUntil - now) / 1000).coerceAtLeast(0)
            "visible %d:%02d".format(left / 60, left % 60)
        }
    }
    T(text.uppercase(), 11.sp, p.g1, mono = true, tracking = 0.08.em, maxLines = 1, modifier = Modifier.padding(end = 10.dp))
}

/** The link in plain words (MainWindow.LinkName). */
private fun linkName(medium: String?) = when (medium ?: "bluetooth") {
    "bluetooth" -> "Bluetooth"
    "lan" -> "Wi-Fi"
    "hotspot", "direct", "phone_hosted" -> "Direct link"
    "same_hotspot" -> "Hotspot"
    else -> medium!!
}

/** The precise link, for Link details (MainWindow.LinkDetail). On the phone, "direct" is our own group. */
private fun linkDetail(medium: String?) = when (medium ?: "bluetooth") {
    "bluetooth" -> "Bluetooth"
    "lan" -> "Wi-Fi LAN"
    "hotspot" -> "Hotspot"
    "direct" -> "Wi-Fi Direct"
    "phone_hosted" -> "Phone's Wi-Fi Direct"
    "same_hotspot" -> "Your hotspot"
    else -> medium!!
}

/** MainWindow.Mb: GB with two decimals, whole MB from 10 up, one decimal below. */
private fun mb(b: Long) = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 10_000_000 -> "%.0f MB".format(b / 1e6)
    else -> "%.1f MB".format(maxOf(0.1, b / 1e6))
}

/** MainWindow.Rate: whole MB/s from 10 up, one decimal below. */
private fun statusRate(bps: Float) = if (bps >= 10e6f) "%.0f MB/s".format(bps / 1e6f) else "%.1f MB/s".format(bps / 1e6f)

@Composable
private fun Setting(label: String, value: String, note: String?, chevron: Boolean = false, onClick: (() -> Unit)?) {
    val p = LocalPal.current
    // the chevron is centred on the label + value block, not on the value line
    Row(
        // no rounded clip: its corner shaved the first letter of a note's last line ("once" -> "nce")
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            T(label, 13.sp, p.g1)
            T(value, 17.sp, weight = 500, maxLines = 1)
            note?.let { T(it, 12.sp, p.g1) }
        }
        if (chevron) T("›", 22.sp, p.g1)
    }
}

// ------------------------------------------------------------------ the notice card

/** Every pop-up is this card: an "i" whose ring draws on, the stem follows, the dot drops in. */
@Composable
private fun NoticeCard() {
    val p = LocalPal.current
    val n = Drift.notice
    AnimatedVisibility(n != null, enter = fadeIn(tween(250)) + slideInVertically(settle()) { -30 }, exit = fadeOut(tween(200))) {
        val shown = remember { mutableStateOf(n) }
        if (n != null) shown.value = n
        val cur = shown.value ?: return@AnimatedVisibility
        LaunchedEffect(cur) { if (!cur.lasting) { delay(5000); if (Drift.notice == cur) Drift.notice = null } }
        Row(
            Modifier.padding(top = 56.dp, start = 16.dp, end = 16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(14.dp)).background(p.bg).border(1.dp, p.g2, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            InfoMark(p.fg)
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(cur.title, 14.sp, weight = 500)
                cur.detail?.let { T(it, 12.5.sp, p.g1) }
                cur.action?.let { (label, run) -> Spacer(Modifier.height(6.dp)); Pill(label, primary = true, tight = true) { run() } }
            }
            T("×", 18.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Drift.notice = null }.padding(horizontal = 6.dp))
        }
    }
}

@Composable
private fun InfoMark(c: Color) {
    val ring = remember { Animatable(0f) }
    val stem = remember { Animatable(0f) }
    val dot = remember { Animatable(0f) }
    val time by rememberTime()
    LaunchedEffect(Unit) {
        ring.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
        stem.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        dot.animateTo(1f, drop())
    }
    Canvas(Modifier.size(20.dp)) {
        val w = 1.5.dp.toPx()
        val r = size.minDimension / 2 - w
        drawArc(c, -90f, 360f * ring.value, false, topLeft = Offset(w, w), size = androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(w, cap = StrokeCap.Round))
        val cx = size.width / 2
        val top = size.height * 0.45f
        val bottom = size.height * 0.72f
        if (stem.value > 0f) drawLine(c, Offset(cx, top), Offset(cx, top + (bottom - top) * stem.value), w, StrokeCap.Round)
        val breath = 1f + 0.12f * kotlin.math.sin(time * 2.2f) * dot.value
        if (dot.value > 0f) drawCircle(c, 1.2.dp.toPx() * dot.value * breath, Offset(cx, size.height * 0.30f - (1 - dot.value) * 6.dp.toPx()))
    }
}


// ------------------------------------------------------------------ apps

/** An installed app as its APK files: one, or a base plus splits (what a Play bundle installs from). */
private class AppEntry(val label: String, val pkg: String, val apks: List<java.io.File>)

private fun installedApps(ctx: Context): List<AppEntry> {
    val pm = ctx.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0).mapNotNull { ri ->
        val ai = ri.activityInfo?.applicationInfo ?: return@mapNotNull null
        val paths = listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
        val apks = paths.map { java.io.File(it) }.filter { it.isFile && it.canRead() }
        if (apks.isEmpty()) null else AppEntry(ri.loadLabel(pm).toString(), ai.packageName, apks)
    }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
}

private fun appIcon(ctx: Context, pkg: String): ImageBitmap {
    val d = ctx.packageManager.getApplicationIcon(pkg)
    val bmp = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
    d.setBounds(0, 0, 96, 96)
    d.draw(android.graphics.Canvas(bmp))
    return bmp.asImageBitmap()
}

private fun fileSafe(s: String): String = s.map { if (it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim().ifBlank { "app" }

@Composable
private fun AppsSheet(close: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val apps by produceState<List<AppEntry>?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { installedApps(ctx) }.getOrDefault(emptyList()) }
    }
    val picked = remember { mutableStateListOf<String>() }
    var packing by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = apps
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(list) {
        if (list != null && !restored) {
            restored = true
            val existingPkgs = Drift.outbox?.kinds?.mapNotNull { k ->
                if (k.startsWith("app|")) k.split("|", limit = 3).getOrNull(1) else null
            }?.toHashSet().orEmpty()
            for (a in list) if (a.pkg in existingPkgs && a.pkg !in picked) picked.add(a.pkg)
        }
    }
    BackHandler(enabled = searchOpen) {
        if (query.isNotEmpty()) query = "" else { searchOpen = false; focusManager.clearFocus() }
    }
    LaunchedEffect(searchOpen, list) {
        if (searchOpen && list != null) {
            delay(60)
            runCatching { focus.requestFocus() }
        }
    }
    Column(Modifier.fillMaxSize().background(p.bg).systemBarsPadding().imePadding().padding(start = 20.dp, end = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Apps", 17.sp, weight = 600, tracking = (-0.02).em)
            Spacer(Modifier.weight(1f))
            T("Close", 13.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { close() }.padding(8.dp))
        }
        if (list == null) {
            T("Loading…", 13.sp, p.g1, modifier = Modifier.padding(top = 24.dp))
        } else {
            val trimmed = query.trim()
            val filtered = remember(list, trimmed) {
                if (trimmed.isEmpty()) list else list.filter { it.label.startsWith(trimmed, ignoreCase = true) }
            }
            if (filtered.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    T("No apps match “$trimmed”", 13.sp, p.g1)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    gridItems(filtered, key = { it.pkg }) { a ->
                        val on = a.pkg in picked
                        val icon by produceState<ImageBitmap?>(null, a.pkg) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { appIcon(ctx, a.pkg) }.getOrNull() }
                        }
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(if (on) p.fg.copy(alpha = 0.10f) else Color.Transparent)
                                .border(1.dp, if (on) p.fg else Color.Transparent, RoundedCornerShape(14.dp))
                                .clickable { if (on) picked.remove(a.pkg) else picked.add(a.pkg) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(Modifier.size(46.dp)) {
                                icon?.let { Image(it, null, Modifier.size(46.dp)) }
                                if (on) {
                                    Box(
                                        Modifier.align(Alignment.TopEnd).size(16.dp).clip(RoundedCornerShape(50)).background(p.fg),
                                        contentAlignment = Alignment.Center,
                                    ) { T("✓", 9.sp, p.bg, weight = 700) }
                                }
                            }
                            T(a.label, 12.sp, p.fg, weight = 500, maxLines = 1)
                            T(size(a.apks.sumOf { it.length() }) + (if (a.apks.size > 1) " · ${a.apks.size} parts" else ""), 10.sp, p.g1, maxLines = 1)
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!searchOpen) {
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).border(1.dp, p.g2, RoundedCornerShape(12.dp))
                            .clickable { searchOpen = true }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SearchIcon(p.fg, Modifier.size(15.dp))
                        T("Search", 14.sp, p.fg, weight = 500, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    Row(
                        Modifier.weight(1f).clip(RoundedCornerShape(50)).background(p.fg.copy(alpha = 0.08f))
                            .border(1.dp, p.g2, RoundedCornerShape(12.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(32.dp).clip(RoundedCornerShape(50)).clickable {
                                if (query.isNotEmpty()) query = "" else { searchOpen = false; focusManager.clearFocus() }
                            },
                            contentAlignment = Alignment.Center,
                        ) { BackIcon(p.fg, Modifier.size(16.dp)) }
                        Box(Modifier.weight(1f).padding(horizontal = 2.dp), contentAlignment = Alignment.CenterStart) {
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(color = p.fg, fontSize = 14.sp, fontFamily = Geist, fontWeight = FontWeight(500)),
                                cursorBrush = SolidColor(p.fg),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            )
                            if (query.isEmpty()) {
                                T("Search apps", 14.sp, p.g1.copy(alpha = 0.55f), weight = 400, maxLines = 1)
                            }
                        }
                        if (query.isNotEmpty()) {
                            Box(
                                Modifier.size(30.dp).clip(RoundedCornerShape(50)).clickable { query = "" },
                                contentAlignment = Alignment.Center,
                            ) { CloseIcon(p.g1, Modifier.size(11.dp)) }
                        }
                    }
                }
                Pill(
                    if (packing) "Packing…" else if (picked.isEmpty()) "Pick apps to send" else "Send ${picked.size} app${if (picked.size == 1) "" else "s"}",
                    primary = picked.isNotEmpty(),
                    tight = true,
                ) {
                    if (picked.isEmpty() || packing) return@Pill
                    packing = true
                    val selectedPkgs = picked.toList()
                    val currentList = list
                    scope.launch {
                        try {
                            val (outUris, outNames, outKinds) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                val box = Drift.outbox
                                val keepUris = ArrayList<Uri>()
                                val keepNames = ArrayList<String>()
                                val keepKinds = ArrayList<String>()
                                if (box != null && box.text == null) {
                                    for (i in box.uris.indices) {
                                        val k = box.kinds.getOrNull(i) ?: "file"
                                        if (!k.startsWith("app|")) {
                                            keepUris += box.uris[i]
                                            keepNames += box.names.getOrNull(i) ?: ""
                                            keepKinds += k
                                        }
                                    }
                                }
                                val byPkg = currentList.associateBy { it.pkg }
                                val appDir = java.io.File(ctx.cacheDir, "apps").apply { mkdirs() }
                                val extDir = ctx.externalCacheDir?.let { java.io.File(it, "apps").apply { mkdirs() } }
                                val filesDir = java.io.File(ctx.filesDir, "apks").apply { mkdirs() }
                                val packedItems: List<Triple<Uri, String, String>> = selectedPkgs.map { pkg ->
                                    async {
                                        val a = byPkg[pkg] ?: return@async emptyList<Triple<Uri, String, String>>()
                                        val label = fileSafe(a.label)
                                        if (a.apks.size == 1) {
                                            listOf(Triple(Uri.fromFile(a.apks[0]), "$label.apk", "app|${a.pkg}|$label"))
                                        } else {
                                            val newest = a.apks.maxOf { it.lastModified() }
                                            val need = a.apks.sumOf { it.length() } + 65536L
                                            fun tryDir(dir: java.io.File?): java.io.File? {
                                                if (dir == null) return null
                                                val dest = java.io.File(dir, "${fileSafe(a.pkg)}.apks")
                                                if (dest.exists() && dest.length() > 0L && dest.lastModified() >= newest) return dest
                                                if (dir.usableSpace <= need) return null
                                                return if (packApksStore(a.apks, dest) && dest.exists() && dest.length() > 0L) dest else null
                                            }
                                            val zip = tryDir(appDir) ?: tryDir(extDir) ?: tryDir(filesDir)
                                            if (zip != null) {
                                                listOf(Triple(Uri.fromFile(zip), "$label.apks", "app|${a.pkg}|$label"))
                                            } else {
                                                // storage truly can't pack: send flat parts, never a folder
                                                a.apks.map { f -> Triple(Uri.fromFile(f), "${label}_${f.name}", "app|${a.pkg}|$label") }
                                            }
                                        }
                                    }
                                }.awaitAll().flatten()
                                val uris = ArrayList<Uri>()
                                val names = ArrayList<String>()
                                val kinds = ArrayList<String>()
                                for ((u, n, k) in packedItems) { uris += u; names += n; kinds += k }
                                Triple(keepUris + uris, keepNames + names, keepKinds + kinds)
                            }
                            Drift.outbox = Outbox(outUris, null, outNames, outKinds)
                            if (outUris.isNotEmpty()) Drift.scan(true)
                            close()
                        } finally {
                            packing = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val r = size.minDimension * 0.34f
        val c = Offset(size.width * 0.43f, size.height * 0.43f)
        val stroke = size.minDimension * 0.11f
        drawCircle(color, r, c, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawLine(color, Offset(c.x + r * 0.72f, c.y + r * 0.72f), Offset(size.width * 0.90f, size.height * 0.90f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
private fun BackIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.minDimension * 0.11f
        val y = size.height / 2
        drawLine(color, Offset(size.width * 0.15f, y), Offset(size.width * 0.88f, y), w, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.42f, size.height * 0.20f), Offset(size.width * 0.15f, y), w, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.15f, y), Offset(size.width * 0.42f, size.height * 0.80f), w, StrokeCap.Round)
    }
}

@Composable
private fun CloseIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.minDimension * 0.14f
        drawLine(color, Offset(size.width * 0.15f, size.height * 0.15f), Offset(size.width * 0.85f, size.height * 0.85f), w, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.85f, size.height * 0.15f), Offset(size.width * 0.15f, size.height * 0.85f), w, StrokeCap.Round)
    }
}


// ------------------------------------------------------------------ results and history

/** After a transfer that didn't finish: how many went through, and each file's fate. */
@Composable
private fun FileResults(t: Transfer) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val res = t.results()
    T("${res.count { it == FileResult.OK }} of ${t.files.size} ${if (t.incoming) "received" else "sent"}", 13.sp, p.fg, weight = 500)
    Column(Modifier.heightIn(max = 200.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        t.files.forEachIndexed { i, f ->
            val r = res.getOrElse(i) { FileResult.NOT_SENT }
            val mark = when (r) { FileResult.OK -> "✓"; FileResult.CUT_OFF -> "✗"; else -> "○" }
            val note = when (r) {
                FileResult.OK -> ""
                FileResult.CUT_OFF -> " · cut off"
                else -> if (t.incoming) " · not received" else " · not sent"
            }
            val uri = if (t.incoming && r == FileResult.OK) {
                val u = t.savedUris.getOrNull(i)?.takeIf { it != Uri.EMPTY }
                    ?: t.savedPaths.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { fileUriFor(ctx, it) }
                u
            } else null
            T(
                "$mark  ${f.name}$note", 13.sp,
                if (r == FileResult.OK) p.g1 else p.fg,
                maxLines = 1,
                modifier = if (uri != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable { openSavedUri(ctx, uri, f.name) }.padding(vertical = 2.dp) else Modifier,
            )
        }
    }
}

private fun stamp(time: Long): String =
    java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(time))

@Composable
private fun HistorySheet(close: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var open by remember { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxSize().background(p.bg).systemBarsPadding().padding(start = 20.dp, end = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            T("History", 17.sp, weight = 600, tracking = (-0.02).em)
            Spacer(Modifier.weight(1f))
            if (History.items.isNotEmpty()) {
                T("Clear", 13.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { History.clear(); open = null }.padding(8.dp))
            }
            T("Close", 13.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { close() }.padding(8.dp))
        }
        if (History.items.isEmpty()) {
            T("Nothing yet. What you send and receive shows up here.", 13.sp, p.g1, modifier = Modifier.padding(top = 24.dp))
        } else {
            LazyColumn(Modifier.weight(1f).padding(top = 8.dp, bottom = 16.dp)) {
                items(History.items.reversed(), key = { "${it.time}-${it.title}-${it.incoming}" }) { h ->
                    val isOpen = open == h.time
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .clickable { open = if (isOpen) null else h.time }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        T(h.title, 15.sp, weight = 500, maxLines = 1)
                        T("${if (h.incoming) "From" else "To"} ${h.peer} · ${size(h.total)} · ${stamp(h.time)}", 12.sp, p.g1, maxLines = 1)
                        val what = when (h.state) {
                            "Done" -> if (h.incoming) "Received" else "Sent"
                            "Cancelled" -> "Cancelled"
                            else -> "Didn't go through"
                        }
                        T(
                            if (h.state != "Done" && h.count > 0) "$what · ${h.okCount} of ${h.count}" else what,
                            12.sp, if (h.state == "Done") p.g1 else p.fg, maxLines = 1,
                        )
                        if (isOpen) {
                            for (f in h.files) {
                                val mark = when (f.result) { FileResult.OK -> "✓"; FileResult.CUT_OFF -> "✗"; else -> "○" }
                                val uri = if (h.incoming && f.result == FileResult.OK) resolveHistoryUri(ctx, f) else null
                                T(
                                    "$mark  ${f.name}", 12.sp,
                                    if (f.result == FileResult.OK) p.g1 else p.fg,
                                    maxLines = 1,
                                    modifier = if (uri != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable { openSavedUri(ctx, uri, f.name) }.padding(vertical = 2.dp) else Modifier,
                                )
                            }
                            if (h.count > h.files.size) T("+ ${h.count - h.files.size} more", 12.sp, p.g1)
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                val firstPath = h.files.firstOrNull { it.result == FileResult.OK && !it.path.isNullOrBlank() }?.path
                                if (h.incoming && firstPath != null) {
                                    T("Open folder ›", 12.sp, p.g1, weight = 500,
                                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { Drift.openFolderPath(ctx, firstPath) }.padding(vertical = 4.dp))
                                }
                                T("Delete", 12.sp, p.g1, weight = 500,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { History.remove(h); open = null }.padding(vertical = 4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ app updates

private fun updateStatus(): String = when (Updater.phase) {
    Updater.Phase.Downloading -> "Downloading ${(Updater.progress * 100).toInt()}%"
    Updater.Phase.Ready -> "Ready to install"
    Updater.Phase.Failed -> Updater.problem ?: "Download failed"
    else -> "Update available"
}

/** What the Settings row says about the last check. */
private fun updateCheckLabel(): String = when {
    Updater.checking -> "Checking…"
    Updater.outcome == Updater.Outcome.UpToDate -> "You're up to date"
    Updater.outcome == Updater.Outcome.Error -> "Couldn't check. Are you online?"
    Updater.outcome == Updater.Outcome.Found -> "Update found"
    else -> "v${Updater.current}"
}

/** The progress line under the banner and in the popup, drawn in the style of the look you picked. */
@Composable
private fun UpdateLine(progress: Float, modifier: Modifier = Modifier) {
    val p = LocalPal.current
    val pr = progress.coerceIn(0f, 1f)
    val pulse by rememberInfiniteTransition(label = "upd").animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "pulse")
    val wave = kotlin.math.sin(pulse * 6.2832f)
    when (Drift.look) {
        // ink: a liquid line with a drop at its head that swells and settles
        Look.Ink -> Canvas(modifier.fillMaxWidth().height(14.dp)) {
            val y = size.height / 2
            val w = 3.dp.toPx()
            drawLine(p.fg.copy(alpha = 0.12f), Offset(w, y), Offset(size.width - w, y), w, StrokeCap.Round)
            val x = w + (size.width - 2 * w) * pr
            if (x > w) drawLine(p.fg, Offset(w, y), Offset(x, y), w, StrokeCap.Round)
            drawCircle(p.fg, w * (1.25f + 0.35f * wave), Offset(x, y))
        }
        // field: a row of dots that light up, the next one breathing
        Look.Field -> Canvas(modifier.fillMaxWidth().height(14.dp)) {
            val step = 10.dp.toPx()
            val n = (size.width / step).toInt().coerceAtLeast(2)
            val lit = (n * pr).toInt()
            for (k in 0 until n) {
                val x = step / 2 + k * (size.width - step) / (n - 1)
                val r = when {
                    k == lit -> 2.5.dp.toPx() * (1f + 0.5f * wave)
                    k < lit -> 2.2.dp.toPx()
                    else -> 1.4.dp.toPx()
                }
                drawCircle(if (k <= lit) p.fg else p.fg.copy(alpha = 0.2f), r, Offset(x, size.height / 2))
            }
        }
        // monolith: a plain flat bar, no ornament
        else -> Box(modifier.fillMaxWidth().height(4.dp).background(p.fg.copy(alpha = 0.12f))) {
            Box(Modifier.fillMaxWidth(pr.coerceAtLeast(0.01f)).height(4.dp).background(p.fg))
        }
    }
}

/** Home only: a newer version is out. i = release notes, Skip = never offer this version again, x = hide until the app is opened fresh. */
@Composable
private fun UpdateBar(openNotes: () -> Unit) {
    val p = LocalPal.current
    val i = Updater.info ?: return
    val phase = Updater.phase
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(18.dp))
            .background(p.fg.copy(alpha = 0.08f)).padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f)) {
                T("DriftX ${i.version} · ${size(i.size)}", 13.sp, weight = 600, maxLines = 1)
                T(updateStatus(), 12.sp, p.g1, maxLines = 1)
            }
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(50)).background(p.fg.copy(alpha = 0.14f)).clickable { openNotes() },
                contentAlignment = Alignment.Center,
            ) { T("i", 13.sp, weight = 700) }
            if (phase == Updater.Phase.Available) {
                T("Skip", 13.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Updater.skip() }.padding(horizontal = 10.dp, vertical = 8.dp))
            }
            when (phase) {
                Updater.Phase.Available -> Pill("Update", primary = true, tight = true) { Updater.download() }
                Updater.Phase.Failed -> Pill("Retry", primary = true, tight = true) { Updater.download() }
                Updater.Phase.Ready -> Pill("Install", primary = true, tight = true) { Updater.install() }
                else -> {}
            }
            T("×", 22.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { Updater.dismiss() }.padding(horizontal = 10.dp, vertical = 2.dp))
        }
        if (phase == Updater.Phase.Downloading) UpdateLine(Updater.progress, Modifier.padding(end = 8.dp))
    }
}

/** The release notes from GitHub, with Dismiss on the left, Update on the right, and a cross that closes it while a download carries on. */
@Composable
private fun UpdateSheet(close: () -> Unit) {
    val p = LocalPal.current
    val i = Updater.info ?: return
    val phase = Updater.phase
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() }
            .systemBarsPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
                .background(p.fg.copy(alpha = 0.10f).compositeOver(p.bg))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    T("Release notes", 17.sp, weight = 600, tracking = (-0.02).em)
                    T("DriftX ${i.version} · ${size(i.size)}", 12.sp, p.g1)
                }
                T("×", 24.sp, p.g1, modifier = Modifier.clip(RoundedCornerShape(50)).clickable { close() }.padding(horizontal = 10.dp))
            }
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                T(releaseNotesText(i.notes), 13.sp, p.g1)
            }
            when (phase) {
                Updater.Phase.Downloading -> { UpdateLine(Updater.progress); T(updateStatus(), 12.sp, p.g1) }
                Updater.Phase.Failed -> T(Updater.problem ?: "Download failed", 12.sp, p.fg)
                else -> {}
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Dismiss", modifier = Modifier.weight(1f)) { close() }
                when (phase) {
                    Updater.Phase.Ready -> Pill("Install", primary = true, modifier = Modifier.weight(1f)) { Updater.install() }
                    Updater.Phase.Downloading -> Pill("Downloading…", modifier = Modifier.weight(1f)) {}
                    Updater.Phase.Failed -> Pill("Try again", primary = true, modifier = Modifier.weight(1f)) { Updater.download() }
                    else -> Pill("Update", primary = true, modifier = Modifier.weight(1f)) { Updater.download() }
                }
            }
        }
    }
}


private fun packApksStore(src: List<java.io.File>, dest: java.io.File): Boolean {
    val tmp = java.io.File(dest.parentFile, dest.name + "." + System.nanoTime() + ".tmp")
    return try {
        val fos = java.io.FileOutputStream(tmp)
        val bos = java.io.BufferedOutputStream(fos, 1 shl 22)
        val zos = object : java.util.zip.ZipOutputStream(bos) {
            init {
                buf = ByteArray(1 shl 20)
                def.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
            }
        }
        zos.use { z ->
            for (f in src) {
                z.putNextEntry(java.util.zip.ZipEntry(f.name))
                f.inputStream().use { it.copyTo(z, 1 shl 20) }
                z.closeEntry()
            }
        }
        if (tmp.length() > 0L) {
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
        dest.exists() && dest.length() > 0L
    } catch (e: Throwable) {
        false
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}


private fun fileUriFor(ctx: Context, path: String): Uri? = runCatching {
    val f = File(path)
    if (!f.exists()) null else androidx.core.content.FileProvider.getUriForFile(ctx, "app.driftx.logs", f)
}.getOrNull()

private fun resolveHistoryUri(ctx: Context, f: HistoryFile): Uri? {
    val raw = f.uri?.takeIf { it.isNotBlank() }
    if (raw != null) runCatching { Uri.parse(raw) }.getOrNull()?.let { return it }
    f.path?.takeIf { it.isNotBlank() }?.let { p -> fileUriFor(ctx, p)?.let { return it } }
    Drift.findSavedFile(f.name)?.let { p -> fileUriFor(ctx, p)?.let { return it } }
    return null
}

private fun openSavedUri(ctx: Context, uri: Uri, name: String) {
    val ext = name.substringAfterLast('.', "").lowercase()
    val mime = when (ext) {
        "apk" -> "application/vnd.android.package-archive"
        "apks", "xapk", "apkm", "aab" -> "application/octet-stream"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: ctx.contentResolver.getType(uri)
            ?: "*/*"
    }
    val target = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (ext == "apk") {
        val direct = Intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(direct) }.onFailure {
            Drift.notice = Notice("Can't open $name", it.message)
        }
        return
    }
    val chooser = Intent.createChooser(target, "Open $name")
    chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    chooser.clipData = ClipData.newRawUri("", uri)
    runCatching { ctx.startActivity(chooser) }.onFailure {
        Drift.notice = Notice("Can't open $name", it.message)
    }
}

@Composable
private fun TrustedRenameDialog(device: TrustedDevice, onDismiss: () -> Unit) {
    val p = LocalPal.current
    var text by remember { mutableStateOf(Drift.trustedAliasMap[device.id] ?: device.name) }
    BackHandler(enabled = true) { onDismiss() }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
            .systemBarsPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                .background(p.fg.copy(alpha = 0.035f).compositeOver(p.bg))
                .border(1.dp, p.g2.copy(alpha = 0.7f), RoundedCornerShape(28.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("Rename trusted device", 19.sp, p.fg, weight = 600, tracking = (-0.02).em)
            T(device.id.uppercase(), 11.sp, p.g1, mono = true, tracking = 0.06.em, maxLines = 1)
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(40) },
                singleLine = true,
                textStyle = TextStyle(color = p.fg, fontSize = 16.sp, fontFamily = Geist, fontWeight = FontWeight(500)),
                cursorBrush = SolidColor(p.fg),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { Drift.setTrustedAlias(device.id, text); onDismiss() }),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, p.g2, RoundedCornerShape(14.dp)).padding(12.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Cancel", modifier = Modifier.weight(1f)) { onDismiss() }
                Pill("Save", primary = true, modifier = Modifier.weight(1f)) { Drift.setTrustedAlias(device.id, text); onDismiss() }
            }
        }
    }
}


// ------------------------------------------------------------------ QR

@Composable
private fun QrCircleButton(label: String, onClick: () -> Unit, icon: @Composable (Color) -> Unit) {
    val p = LocalPal.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))
                .border(1.dp, p.g2, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { icon(p.fg) }
        T(label, 11.sp, p.g1, weight = 500, maxLines = 1)
    }
}

@Composable
private fun QrIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = s * 0.085f
        fun finder(x: Float, y: Float) {
            val sz = s * 0.30f
            drawRect(color, Offset(x, y), androidx.compose.ui.geometry.Size(sz, sz), style = Stroke(stroke))
            drawRect(color, Offset(x + sz * 0.31f, y + sz * 0.31f), androidx.compose.ui.geometry.Size(sz * 0.38f, sz * 0.38f))
        }
        finder(s * 0.04f, s * 0.04f)
        finder(s * 0.66f, s * 0.04f)
        finder(s * 0.04f, s * 0.66f)
        val dot = s * 0.09f
        drawRect(color, Offset(s * 0.42f, s * 0.42f), androidx.compose.ui.geometry.Size(dot, dot))
        drawRect(color, Offset(s * 0.57f, s * 0.42f), androidx.compose.ui.geometry.Size(dot, dot))
        drawRect(color, Offset(s * 0.42f, s * 0.57f), androidx.compose.ui.geometry.Size(dot, dot))
        drawRect(color, Offset(s * 0.72f, s * 0.57f), androidx.compose.ui.geometry.Size(dot, dot))
        drawRect(color, Offset(s * 0.57f, s * 0.72f), androidx.compose.ui.geometry.Size(dot, dot))
        drawRect(color, Offset(s * 0.72f, s * 0.72f), androidx.compose.ui.geometry.Size(dot, dot))
    }
}

@Composable
private fun ScanFrameIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val c = s * 0.10f
        val arm = s * 0.26f
        val w = s * 0.095f
        // four corner brackets
        drawLine(color, Offset(c, c), Offset(c + arm, c), w, StrokeCap.Round)
        drawLine(color, Offset(c, c), Offset(c, c + arm), w, StrokeCap.Round)
        drawLine(color, Offset(s - c, c), Offset(s - c - arm, c), w, StrokeCap.Round)
        drawLine(color, Offset(s - c, c), Offset(s - c, c + arm), w, StrokeCap.Round)
        drawLine(color, Offset(c, s - c), Offset(c + arm, s - c), w, StrokeCap.Round)
        drawLine(color, Offset(c, s - c), Offset(c, s - c - arm), w, StrokeCap.Round)
        drawLine(color, Offset(s - c, s - c), Offset(s - c - arm, s - c), w, StrokeCap.Round)
        drawLine(color, Offset(s - c, s - c), Offset(s - c, s - c - arm), w, StrokeCap.Round)
        // horizontal scan line
        drawLine(color.copy(alpha = 0.75f), Offset(s * 0.26f, s * 0.5f), Offset(s * 0.74f, s * 0.5f), w * 0.7f, StrokeCap.Round)
    }
}

@Composable
private fun QrDisplayOverlay(modifier: Modifier = Modifier) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val payload = Qr.payload ?: Qr.lastPayload
    Column(
        modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            Qr.switchingBand -> {
                val bandLabel = if (Qr.using24Ghz) "2.4 GHz" else "5 GHz"
                Box(
                    Modifier.fillMaxWidth(0.86f).aspectRatio(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF121212)),
                    contentAlignment = Alignment.Center,
                ) {
                    QrReshuffleMatrix(
                        bandLabel = bandLabel,
                        modifier = Modifier.fillMaxSize().padding(18.dp),
                    )
                }
                T("Switching to $bandLabel…", 15.sp, p.fg, weight = 600, maxLines = 1)
                T("Regenerating QR code", 12.sp, p.g1, maxLines = 1)
            }
            payload != null -> {
                val qrBg = Color(0xFFE8E8E8)
                val qrShape = RoundedCornerShape(18.dp)
                val encoded = remember(payload, Qr.using24Ghz) { Qr.encode(payload) }
                val bmp = remember(encoded, Qr.using24Ghz) { Qr.generateQrBitmap(encoded, 768) }
                key(encoded, Qr.using24Ghz) {
                    Box(
                        Modifier.fillMaxWidth(0.86f).aspectRatio(1f)
                            .clip(qrShape)
                            .background(qrBg)
                            .border(1.dp, Color(0xFF1A1A1A), qrShape)
                            .padding(6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) Image(bmp, contentDescription = "QR code", modifier = Modifier.fillMaxSize())
                        else T("QR unavailable", 13.sp, Color(0xFF101010))
                    }
                }
                T(payload.name, 15.sp, p.fg, weight = 600, maxLines = 1)
                T("Scan this on the other device", 12.sp, p.g1, maxLines = 1)
            }
            else -> {
                Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
                    T("…", 32.sp, p.fg, weight = 600)
                }
                T("Starting receiver…", 13.sp, p.g1, maxLines = 1)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val no5g = !P2p.supports5GHz(ctx)
            Pill(
                if (no5g || Qr.using24Ghz) "Try 5 GHz" else "Try 2.4 GHz",
                false,
                tight = true,
                roundedRect = true,
                modifier = if (no5g) Modifier.alpha(0.4f) else Modifier,
            ) {
                if (no5g) {
                    Drift.notice = Notice("5 GHz unavailable", "This phone's Wi-Fi Direct hardware only supports 2.4 GHz.")
                } else if (!Qr.switchingBand) {
                    Qr.toggleBand(ctx.applicationContext)
                }
            }
            Spacer(Modifier.width(6.dp))
            Pill("Close", false, tight = true, roundedRect = true) { Qr.stopHosting(ctx.applicationContext) }
        }
    }
}

@Composable
private fun QrScannerOverlay(onScanned: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) {
            Drift.notice = Notice("Camera permission needed", "Allow camera access to scan QR codes.", lasting = false)
            onClose()
        }
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA)
    }

    val lifecycleOwner = ctx as? androidx.lifecycle.LifecycleOwner
    val analysisExecutor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdown() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission && lifecycleOwner != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    val previewView = PreviewView(c)
                    val providerFuture = ProcessCameraProvider.getInstance(c)
                    providerFuture.addListener({
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(analysisExecutor, QrAnalyzer { text -> onScanned(text) })
                        runCatching {
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner!!, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        }
                    }, ContextCompat.getMainExecutor(c))
                    previewView
                },
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                T("Waiting for camera permission…", 14.sp, Color.White)
            }
        }
        if (hasPermission) ScanFrame(Modifier.fillMaxSize())
        // Top bar (close)
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp).align(Alignment.TopStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T("←  Scan QR", 16.sp, Color.White, weight = 600,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { onClose() }.padding(8.dp))
        }
        // Hint at bottom
        Box(Modifier.fillMaxWidth().padding(bottom = 48.dp).align(Alignment.BottomCenter), contentAlignment = Alignment.Center) {
            T("Point at the receiver's QR code", 13.sp, Color.White.copy(alpha = 0.85f), maxLines = 1)
        }
    }
}


/** A square to aim the camera with: everything outside it is dimmed and the corners are marked. */
@Composable
private fun ScanFrame(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val side = minOf(size.width, size.height) * 0.62f
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f - size.height * 0.04f
        val hole = Path().apply { addRoundRect(RoundRect(left, top, left + side, top + side, CornerRadius(10.dp.toPx()))) }
        clipPath(hole, clipOp = ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.55f)) }
        val arm = side * 0.16f
        val sw = 4.dp.toPx()
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(Color.White, Offset(x, y), Offset(x + dx * arm, y), sw, StrokeCap.Round)
            drawLine(Color.White, Offset(x, y), Offset(x, y + dy * arm), sw, StrokeCap.Round)
        }
        corner(left, top, 1f, 1f)
        corner(left + side, top, -1f, 1f)
        corner(left, top + side, 1f, -1f)
        corner(left + side, top + side, -1f, -1f)
    }
}

@Composable
private fun QrReshuffleMatrix(bandLabel: String, modifier: Modifier = Modifier) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(90)
            tick++
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            val cells = 15
            val gap = 2.dp.toPx()
            val cellSize = (size.minDimension - gap * (cells - 1)) / cells
            val offsetX = (size.width - (cellSize * cells + gap * (cells - 1))) / 2f
            val offsetY = (size.height - (cellSize * cells + gap * (cells - 1))) / 2f
            for (r in 0 until cells) {
                for (c in 0 until cells) {
                    val isFinder = (r < 3 && c < 3) || (r < 3 && c >= cells - 3) || (r >= cells - 3 && c < 3)
                    val hash = ((r * 31 + c * 17 + tick * 13) * 1103515245 + 12345) ushr 16
                    val drawCell = if (isFinder) ((r == 0 || r == 2 || c == 0 || c == 2) || (r == 1 && c == 1))
                    else (hash % 3 == 0)
                    if (drawCell) {
                        drawRect(
                            color = if (isFinder) Color(0xFFE6E6E6) else Color(0xFF9E9E9E).copy(alpha = 0.72f),
                            topLeft = androidx.compose.ui.geometry.Offset(
                                offsetX + c * (cellSize + gap),
                                offsetY + r * (cellSize + gap),
                            ),
                            size = androidx.compose.ui.geometry.Size(cellSize, cellSize),
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .background(Color.White, RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText(text = "Switching to $bandLabel...", style = TextStyle(color = Color.Black))
        }
    }
}
