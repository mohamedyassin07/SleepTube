package com.sleeptube

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

/*
 * TV / kids UI style (Settings → شكل الواجهة). Two screens:
 *  - TvHome: one big card per "channel": المنوعات (root videos) always first, then the playlist
 *    folders. Each card shows the video whose turn it is.
 *  - TvChannel: a full-width pager of very large thumbnails, swipe left/right between videos,
 *    thick watched-progress bar always at the top, small title.
 */

/** One card on the TV home screen. [dir] = folder document id, null for المنوعات (root). */
data class TvChannel(val key: String, val name: String, val dir: String?, val videos: List<VideoItem>)

const val MISC_NAME = "المنوعات"

/** Thick progress bar height used everywhere in the TV style. */
val TV_BAR = 10.dp

private val TvAccent = Color(0xFFFFC107)
private val TvTrack = Color(0x55FFFFFF)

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

/** Thick bar, always the same look: filled part in accent colour. Direction follows the layout. */
@Composable
fun ThickBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(TV_BAR).background(TvTrack)) {
        Box(
            Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(TV_BAR).background(TvAccent)
        )
    }
}

@Composable
private fun BigThumb(item: VideoItem?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val thumb by produceState(item?.let { VideoRepo.cachedThumb(it, big = true) }, item?.key) {
        if (value == null && item != null) {
            value = withContext(Dispatchers.IO) { VideoRepo.thumbnail(ctx, item, big = true) }
        }
    }
    Box(modifier.background(Color(0xFF263040)), contentAlignment = Alignment.Center) {
        val b = thumb
        if (b != null) {
            Image(
                b.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Filled.PlayArrow, contentDescription = null,
                tint = Color(0xFFB0BEC5), modifier = Modifier.size(72.dp)
            )
        }
    }
}

/** Focus / selection highlight for d-pad and remote: thick border and a slight zoom. */
@Composable
private fun focusLook(source: MutableInteractionSource): Modifier {
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(20.dp)
    return Modifier
        .scale(if (focused) 1.03f else 1f)
        .border(BorderStroke(if (focused) 4.dp else 0.dp, if (focused) TvAccent else Color.Transparent), shape)
        .clip(shape)
}

@Composable
fun TvHomeScreen(
    channels: List<TvChannel>,
    tick: Int,
    timerText: String?,
    header: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    onSettings: () -> Unit,
    onOpen: (TvChannel) -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("SleepTube", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                if (timerText != null) {
                    Text(timerText, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "الإعدادات", tint = Color.White)
            }
        }
        LazyVerticalGrid(
            // One huge card per row on a phone, more on a tablet / TV.
            columns = GridCells.Adaptive(minSize = 300.dp),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "__header", span = { GridItemSpan(maxLineSpan) }) { header() }
            if (channels.isEmpty()) {
                item(key = "__empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "مفيش فيديوهات لسه. اعمل Share لأي فيديو من يوتيوب واختار SleepTube.",
                        modifier = Modifier.padding(24.dp), color = Color.White
                    )
                }
            }
            items(channels, key = { it.key }) { ch -> ChannelCard(ch, tick) { onOpen(ch) } }
        }
        bottomBar()
    }
}

@Composable
private fun ChannelCard(ch: TvChannel, tick: Int, onClick: () -> Unit) {
    val next = remember(ch.key, tick, ch.videos.size) { nextUpIndex(ch.videos) }
    val video = ch.videos.getOrNull(next)
    val frac = remember(video?.key, tick) { video?.let { watchedFractionOf(it.key) } ?: 0f }
    val source = remember { MutableInteractionSource() }
    Column(
        focusLook(source)
            .background(Color(0xFF1A2230))
            .clickable(interactionSource = source, indication = null, onClick = onClick)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            BigThumb(video, Modifier.fillMaxSize())
            // Bottom shade so the name stays readable on any picture.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0xCC000000))
                )
            )
            Box(
                Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(Color(0x88000000)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(52.dp))
            }
            Row(
                Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("${next + 1} / ${ch.videos.size}", color = Color.White, fontWeight = FontWeight.Bold)
            }
            Text(
                ch.name,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp, vertical = 12.dp),
                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 24.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        ThickBar(frac)
    }
}

/**
 * Videos of one channel for small kids: one very large picture per page, swipe left/right to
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
        if (pager.currentPage != target) pager.scrollToPage(target)
    }
    val current = ch.videos.getOrNull(pager.currentPage)
    val frac = remember(current?.key, tick) { current?.let { watchedFractionOf(it.key) } ?: 0f }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    // In RTL the next page is on the left, so the remote's left key moves forward.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .statusBarsPadding().navigationBarsPadding()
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
        // Always on screen, thicker than usual: how much of the shown video was watched.
        ThickBar(frac)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
            }
            Text(
                ch.name, color = Color(0xFFB0BEC5), modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (timerText != null) {
                Text(timerText, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
            }
            Text("${pager.currentPage + 1} / ${ch.videos.size}", color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp),
            pageSpacing = 12.dp,
            key = { ch.videos[it].key },
        ) { page ->
            val v = ch.videos[page]
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    // As big as the page allows: square on a portrait phone, 16:9 when wide.
                    val ratio = if (maxHeight > maxWidth) 1f else 16f / 9f
                    val wide = maxWidth / maxHeight > ratio
                    Box(
                        Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = wide)
                            .clip(RoundedCornerShape(24.dp))
                            // Tap only (not focusable): the remote is handled by the screen itself.
                            .pointerInput(page) { detectTapGestures { onPlay(page) } }
                    ) {
                        BigThumb(v, Modifier.fillMaxSize())
                        Box(
                            Modifier.align(Alignment.Center).size(96.dp).clip(CircleShape).background(Color(0x88000000)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "شغّل", tint = Color.White, modifier = Modifier.size(72.dp))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                // Title: small, secondary.
                Text(
                    v.title, color = Color(0xFF8A96A3), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
