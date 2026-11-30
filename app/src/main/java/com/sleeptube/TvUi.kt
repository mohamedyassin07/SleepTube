package com.sleeptube

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/*
 * TV / kids UI style (Settings → شكل الواجهة), inspired by a game-console home screen:
 *  - TvHome: full-screen artwork of the selected channel (slow zoom, cross-fade), a row of tiles
 *    on top that grow when selected, the channel name + continue button at the bottom. No app
 *    bar, no bottom bar: settings / subscriptions / rotation are small round buttons in a corner.
 *  - TvChannel: a carousel of very large thumbnails (pages scale / fade as they slide), blurred
 *    artwork behind, thick watched-progress bar always at the top, small title.
 */

/** One tile on the TV home screen. [dir] = folder document id, null for المنوعات (root). */
data class TvChannel(val key: String, val name: String, val dir: String?, val videos: List<VideoItem>)

const val MISC_NAME = "المنوعات"

/** Thick progress bar height used everywhere in the TV style. */
val TV_BAR = 10.dp

private val TvAccent = Color(0xFFFFC107)
private val TvTrack = Color(0x55FFFFFF)
private val Glass = Color(0x66000000)

/**
 * The video whose turn it is: the first one (in list order) that is not finished. When all are
 * finished, starts over from the first. Its saved position is picked up by the player.
 */
fun nextUpIndex(videos: List<VideoItem>): Int {
    if (videos.isEmpty()) return 0
    val i = videos.indexOfFirst { !Prefs.finished(it.key) }
    return if (i < 0) 0 else i
}

fun watchedFractionOf(key: String): Float = when {
    Prefs.finished(key) -> 1f
    else -> {
        val dur = Prefs.duration(key)
        if (dur > 0) (Prefs.position(key).toFloat() / dur).coerceIn(0f, 1f) else 0f
    }
}

/** Misc first (only when it has videos), then the playlist folders in name order. */
fun tvChannels(folders: List<FolderItem>, root: List<VideoItem>): List<TvChannel> {
    val out = ArrayList<TvChannel>(folders.size + 1)
    if (root.isNotEmpty()) out.add(TvChannel("__misc", MISC_NAME, null, root))
    folders.forEach { out.add(TvChannel(it.key, it.name, it.docId, it.videos)) }
    return out
}

/** Thick bar: filled part in accent colour, rounded. Direction follows the layout. */
@Composable
fun ThickBar(fraction: Float, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(500), label = "bar")
    Box(modifier.fillMaxWidth().height(TV_BAR).clip(RoundedCornerShape(TV_BAR / 2)).background(TvTrack)) {
        Box(
            Modifier.fillMaxWidth(animated).fillMaxHeight()
                .clip(RoundedCornerShape(TV_BAR / 2)).background(TvAccent)
        )
    }
}

@Composable
private fun Thumb(item: VideoItem?, modifier: Modifier = Modifier, big: Boolean = true) {
    val ctx = LocalContext.current
    val thumb by produceState(item?.let { VideoRepo.cachedThumb(it, big) }, item?.key, big) {
        if (value == null && item != null) {
            value = withContext(Dispatchers.IO) { VideoRepo.thumbnail(ctx, item, big) }
        }
    }
    Box(modifier.background(Color(0xFF1B2430)), contentAlignment = Alignment.Center) {
        val b = thumb
        if (b != null) {
            Image(
                b.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Filled.PlayArrow, contentDescription = null,
                tint = Color(0xFF6E7C8C), modifier = Modifier.size(48.dp)
            )
        }
    }
}

/** Small round glass button for the corner. */
@Composable
private fun CornerButton(icon: ImageVector, label: String, rotation: Float = 0f, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(Glass)
            .border(1.dp, Color(0x33FFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp).rotate(rotation))
    }
}

/** Settings, subscriptions and screen rotation, side by side. */
@Composable
fun TvCornerButtons(
    landscape: Boolean,
    onRotate: () -> Unit,
    onSubs: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CornerButton(Icons.Filled.Refresh, if (landscape) "رأسي" else "أفقي", rotation = if (landscape) 90f else 0f, onClick = onRotate)
        CornerButton(Icons.Filled.Notifications, "المتابعة", onClick = onSubs)
        CornerButton(Icons.Filled.Settings, "الإعدادات", onClick = onSettings)
    }
}

/** Artwork that fills the screen, cross-fades when [item] changes and slowly zooms. */
@Composable
private fun HeroBackground(item: VideoItem?, blurred: Boolean = false) {
    val zoom = rememberInfiniteTransition(label = "zoom")
    val scale by zoom.animateFloat(
        1f, 1.12f,
        infiniteRepeatable(tween(18_000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "scale"
    )
    Crossfade(targetState = item, animationSpec = tween(700), label = "hero") { v ->
        Thumb(
            v,
            Modifier.fillMaxSize()
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .then(if (blurred) Modifier.blur(24.dp) else Modifier)
        )
    }
    // Shades so text and tiles stay readable on any picture.
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Color(0x99000000), 0.35f to Color(0x22000000), 1f to Color(0xEE000000))
        )
    )
    Box(
        Modifier.fillMaxSize().background(
            Brush.horizontalGradient(0f to Color(0x00000000), 1f to Color(0x88000000))
        )
    )
}

/**
 * Console-style home. [selected] / [onSelect]: the highlighted tile (kept by the caller so it
 * survives returning from the player). Tap a tile to highlight it, tap it again (or the big
 * button) to continue watching.
 */
@Composable
fun TvHomeScreen(
    channels: List<TvChannel>,
    tick: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
    timerText: String?,
    landscape: Boolean,
    overlay: @Composable () -> Unit,
    onRotate: () -> Unit,
    onSubs: () -> Unit,
    onSettings: () -> Unit,
    onOpen: (TvChannel) -> Unit,
) {
    val sel = selected.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
    val ch = channels.getOrNull(sel)
    val next = remember(ch?.key, tick, ch?.videos?.size) { ch?.let { nextUpIndex(it.videos) } ?: 0 }
    val nextVideo = ch?.videos?.getOrNull(next)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val listState = rememberLazyListState()
    LaunchedEffect(sel, channels.size) {
        if (channels.isNotEmpty()) listState.animateScrollToItem((sel - 1).coerceAtLeast(0))
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            // Swipe anywhere to move between tiles.
            .pointerInput(channels.size, sel) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        val min = 60.dp.toPx()
                        if (abs(total) > min) {
                            // RTL: the next tile sits to the left, so dragging right moves forward.
                            val forward = if (rtl) total > 0 else total < 0
                            val n = (sel + if (forward) 1 else -1).coerceIn(0, (channels.size - 1).coerceAtLeast(0))
                            if (n != sel) onSelect(n)
                        }
                    },
                ) { _, amount -> total += amount }
            }
    ) {
        HeroBackground(nextVideo)

        if (channels.isEmpty()) {
            Text(
                "مفيش فيديوهات لسه. اعمل Share لأي فيديو من يوتيوب واختار SleepTube.",
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
                color = Color.White, textAlign = TextAlign.Center
            )
        }

        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 20.dp, end = 20.dp),
                verticalAlignment = Alignment.Top
            ) {
                // Tiles row.
                LazyRow(
                    state = listState,
                    modifier = Modifier.weight(1f).height(150.dp),
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    itemsIndexed(channels, key = { _, c -> c.key }) { i, c ->
                        Tile(c, tick, i == sel, onClick = { if (i == sel) onOpen(c) else onSelect(i) }, onFocus = { onSelect(i) })
                    }
                }
                TvCornerButtons(landscape, onRotate, onSubs, onSettings, Modifier.padding(top = 4.dp))
            }

            Spacer(Modifier.weight(1f))

            // Info of the selected tile; slides in when the selection changes.
            if (ch != null) {
                AnimatedContent(
                    targetState = sel,
                    transitionSpec = {
                        val dir = if (targetState > initialState) 1 else -1
                        val sign = if (rtl) -dir else dir
                        (slideInHorizontally(tween(420)) { w -> sign * w / 4 } + fadeIn(tween(420)))
                            .togetherWith(slideOutHorizontally(tween(260)) { w -> -sign * w / 4 } + fadeOut(tween(260)))
                    },
                    label = "info",
                ) { i ->
                    val c = channels.getOrNull(i) ?: return@AnimatedContent
                    val n = remember(c.key, tick, c.videos.size) { nextUpIndex(c.videos) }
                    val v = c.videos.getOrNull(n)
                    val frac = remember(v?.key, tick) { v?.let { watchedFractionOf(it.key) } ?: 0f }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
                        Text(
                            c.name, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "الحلقة ${n + 1} من ${c.videos.size}" + (v?.let { " • " + it.title } ?: ""),
                            color = Color(0xCCFFFFFF), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(14.dp))
                        ThickBar(frac, Modifier.widthIn(max = 360.dp))
                        Spacer(Modifier.height(18.dp))
                        PlayButton(if (frac > 0f && frac < 1f) "كمّل" else "شغّل") { onOpen(c) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomEnd) {
                Column(Modifier.widthIn(max = 380.dp), horizontalAlignment = Alignment.End) {
                    if (timerText != null) {
                        Text(timerText, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    }
                    overlay()
                }
            }
        }
    }
}

@Composable
private fun PlayButton(text: String, onClick: () -> Unit) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val s by pulse.animateFloat(1f, 1.05f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "s")
    Row(
        Modifier.graphicsLayer { scaleX = s; scaleY = s }
            .shadow(12.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50)).background(Color.White)
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 20.sp)
    }
}

@Composable
private fun Tile(c: TvChannel, tick: Int, isSel: Boolean, onClick: () -> Unit, onFocus: () -> Unit) {
    val size by animateDpAsState(
        if (isSel) 128.dp else 88.dp,
        spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow), label = "tile"
    )
    val lift by animateDpAsState(if (isSel) 0.dp else 8.dp, spring(dampingRatio = 0.7f), label = "lift")
    val n = remember(c.key, tick, c.videos.size) { nextUpIndex(c.videos) }
    val source = remember { MutableInteractionSource() }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = lift)) {
        Box(
            Modifier.size(size)
                .shadow(if (isSel) 18.dp else 4.dp, RoundedCornerShape(18.dp))
                .clip(RoundedCornerShape(18.dp))
                .border(BorderStroke(if (isSel) 3.dp else 1.dp, if (isSel) Color.White else Color(0x44FFFFFF)), RoundedCornerShape(18.dp))
                .onFocusChanged { if (it.isFocused) onFocus() }
                .clickable(interactionSource = source, indication = null, onClick = onClick)
        ) {
            Thumb(c.videos.getOrNull(n), Modifier.fillMaxSize(), big = false)
            if (c.dir == null) {
                // المنوعات: a small mark so it reads as the "everything else" tile.
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000))
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(MISC_NAME, color = Color.White, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}

/**
 * Videos of one channel for small kids: a carousel of very large pictures, swipe left/right to
 * move, tap to play. [focusIndex] / [focusTick]: page to show; changing [focusTick] jumps there
 * again (e.g. when coming back from the player).
 */
@Composable
fun TvChannelScreen(
    ch: TvChannel,
    tick: Int,
    focusIndex: Int,
    focusTick: Int,
    timerText: String?,
    onBack: () -> Unit,
    onPlay: (Int) -> Unit,
) {
    if (ch.videos.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val pager = rememberPagerState(initialPage = focusIndex.coerceIn(0, ch.videos.size - 1)) { ch.videos.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(focusTick) {
        val target = focusIndex.coerceIn(0, ch.videos.size - 1)
        if (pager.currentPage != target) pager.animateScrollToPage(target)
    }
    val current = ch.videos.getOrNull(pager.currentPage)
    val frac = remember(current?.key, tick) { current?.let { watchedFractionOf(it.key) } ?: 0f }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    // In RTL the next page is on the left, so the remote's left key moves forward.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { e ->
                if (e.nativeKeyEvent.action != AndroidKeyEvent.ACTION_DOWN) return@onKeyEvent false
                val step = when (e.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> 0
                    else -> return@onKeyEvent false
                }
                if (step == 0) onPlay(pager.currentPage)
                else scope.launch {
                    pager.animateScrollToPage((pager.currentPage + step).coerceIn(0, ch.videos.size - 1))
                }
                true
            }
    ) {
        HeroBackground(current, blurred = true)

        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            // Always on screen, thicker than usual: how much of the shown video was watched.
            ThickBar(frac, Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CornerButton(Icons.AutoMirrored.Filled.ArrowBack, "رجوع", onClick = onBack)
                Spacer(Modifier.width(12.dp))
                Text(
                    ch.name, color = Color(0xCCFFFFFF), modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold
                )
                if (timerText != null) {
                    Text(timerText, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                }
                Text("${pager.currentPage + 1} / ${ch.videos.size}", color = Color.White, fontWeight = FontWeight.Bold)
            }
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 56.dp),
                pageSpacing = 0.dp,
                key = { ch.videos[it].key },
            ) { page ->
                val v = ch.videos[page]
                Column(
                    Modifier.fillMaxSize().carouselPage(pager, page),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        // As big as the page allows: square on a portrait phone, 16:9 when wide.
                        val ratio = if (maxHeight > maxWidth) 1f else 16f / 9f
                        val wide = maxWidth / maxHeight > ratio
                        Box(
                            Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = wide)
                                .shadow(24.dp, RoundedCornerShape(28.dp))
                                .clip(RoundedCornerShape(28.dp))
                                .border(2.dp, Color(0x55FFFFFF), RoundedCornerShape(28.dp))
                                // Tap only (not focusable): the remote is handled by the screen itself.
                                .pointerInput(page) { detectTapGestures { onPlay(page) } }
                        ) {
                            Thumb(v, Modifier.fillMaxSize())
                            Box(
                                Modifier.align(Alignment.Center).size(96.dp).clip(CircleShape).background(Glass),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = "شغّل", tint = Color.White, modifier = Modifier.size(72.dp))
                            }
                        }
                    }
                    // Title: small, secondary.
                    Text(
                        v.title, color = Color(0x99FFFFFF), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

/** Neighbouring pages shrink, fade and tilt away; the centred one is full size. */
private fun Modifier.carouselPage(state: PagerState, page: Int): Modifier = graphicsLayer {
    val offset = ((state.currentPage - page) + state.currentPageOffsetFraction)
    val f = abs(offset).coerceIn(0f, 1f)
    val s = lerp(1f, 0.82f, f)
    scaleX = s
    scaleY = s
    alpha = lerp(1f, 0.45f, f)
    rotationY = offset.coerceIn(-1f, 1f) * 12f
    cameraDistance = 12f * density
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
