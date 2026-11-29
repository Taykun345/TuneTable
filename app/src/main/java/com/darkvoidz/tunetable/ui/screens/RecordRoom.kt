package com.darkvoidz.tunetable.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.darkvoidz.tunetable.R
import com.darkvoidz.tunetable.data.model.ShelfItem
import com.darkvoidz.tunetable.data.model.artworkAt
import com.darkvoidz.tunetable.data.model.HEADER_ART_PX
import com.darkvoidz.tunetable.data.model.CARD_ART_PX
import com.darkvoidz.tunetable.data.stats.ListeningStats
import com.darkvoidz.tunetable.data.stats.RankedEntry
import com.darkvoidz.tunetable.data.stats.ReplayPeriod
import com.darkvoidz.tunetable.ui.theme.Accent
import com.darkvoidz.tunetable.ui.theme.accentFill
import kotlinx.coroutines.launch
import kotlin.math.abs

// ---- Home ----------------------------------------------------------------

/** The two Home cards into the record room: Crate digging and Your shelf. */
@Composable
fun RecordRoomCards(onOpenCrate: () -> Unit, onOpenShelf: () -> Unit, crateArt: List<String?>) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RoomCard(
            label = stringResource(R.string.crate_digging),
            title = stringResource(R.string.crate_digging_card),
            onClick = onOpenCrate,
            modifier = Modifier.weight(1f),
        ) {
            // A fanned handful of the crate's own sleeves.
            crateArt.take(3).forEachIndexed { i, url ->
                AsyncImage(
                    model = url?.artworkAt(CARD_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-8 - i * 14).dp, y = (-8 - i * 6).dp)
                        .size(58.dp)
                        .rotate(10f - i * 9f)
                        .shadow(6.dp, RoundedCornerShape(6.dp))
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF333333)),
                )
            }
        }
        RoomCard(
            label = stringResource(R.string.record_shelf),
            title = stringResource(R.string.record_shelf_card),
            onClick = onOpenShelf,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                listOf(
                    Color(0xFFE76F51) to 54, Color(0xFF2A9D8F) to 60, Color(0xFFE9C46A) to 50,
                    Color(0xFF8E7DBE) to 62, Color(0xFFF4A261) to 56,
                ).forEach { (c, h) ->
                    Box(Modifier.width(9.dp).height(h.dp).clip(RoundedCornerShape(2.dp)).background(c))
                }
            }
        }
    }
}

@Composable
private fun RoomCard(
    label: String,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    art: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    Box(
        modifier
            .height(138.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    listOf(Accent.Start.copy(alpha = 0.22f), MaterialTheme.colorScheme.surfaceVariant),
                ),
            )
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        art()
        Column(Modifier.width(110.dp)) {
            Text(
                label.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.2.sp,
                color = Accent.Icon,
            )
            Spacer(Modifier.height(4.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 3)
        }
    }
}

// ---- Crate digging ---------------------------------------------------------

/**
 * Recommendations as a crate of records: one sleeve pulled out at a time, the
 * next few standing behind it. Flick up for the next, down for the one before.
 */
@Composable
fun CrateDiggingPage(
    items: List<ShelfItem>,
    onOpen: (ShelfItem) -> Unit,
    onPlay: (ShelfItem) -> Unit,
    contentPadding: PaddingValues,
) {
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.crate_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    var index by remember { mutableIntStateOf(0) }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val current = items[index.coerceIn(0, items.lastIndex)]
    val step: (Int) -> Unit = { by -> index = (index + by).coerceIn(0, items.lastIndex) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        val side = (maxWidth - 64.dp).coerceAtMost(320.dp)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(side + 90.dp)
                    .pointerInput(items.size) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                scope.launch {
                                    val d = drag.value
                                    when {
                                        d < -120f && index < items.lastIndex -> { step(1) }
                                        d > 120f && index > 0 -> { step(-1) }
                                    }
                                    drag.snapTo(0f)
                                }
                            },
                            onDragCancel = { scope.launch { drag.animateTo(0f) } },
                        ) { change, amount ->
                            change.consume()
                            scope.launch { drag.snapTo(drag.value + amount) }
                        }
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                // The sleeves behind, peeking over the crate's lip.
                for (behind in 3 downTo 1) {
                    val item = items.getOrNull(index + behind) ?: continue
                    AsyncImage(
                        model = item.thumbnailUrl?.artworkAt(CARD_ART_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .padding(top = (40 + behind * 16).dp)
                            .size(side * (1f - behind * 0.05f))
                            .graphicsLayer { rotationX = -10f; alpha = 1f - behind * 0.18f }
                            .shadow(8.dp, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF2A2A2A)),
                    )
                }
                // The crate.
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .height(96.dp)
                        .clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF6B4A2E), Color(0xFF3F2A19)))),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Text(
                        "${index + 1} / ${items.size}",
                        modifier = Modifier.padding(bottom = 14.dp),
                        color = Color.White.copy(alpha = 0.6f),
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 3.sp,
                    )
                }
                // The one pulled out, following the finger.
                AsyncImage(
                    model = current.thumbnailUrl?.artworkAt(HEADER_ART_PX),
                    contentDescription = current.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .graphicsLayer {
                            translationY = drag.value * 0.6f
                            rotationZ = -3f + drag.value / 80f
                        }
                        .size(side)
                        .shadow(24.dp, RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF2A2A2A))
                        .clickable { onOpen(current) },
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                current.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                current.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = index > 0) { step(-1) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = stringResource(R.string.widget_previous))
                }
                Row(
                    Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(CircleShape)
                        .accentFill(CircleShape)
                        .clickable { onPlay(current) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Accent.OnFill)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.play), color = Accent.OnFill, fontWeight = FontWeight.Bold)
                }
                Box(
                    Modifier
                        .height(52.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onOpen(current) }
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.open), fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.crate_hint),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- Record shelf ----------------------------------------------------------

/**
 * Your most played albums, all time, as record spines on shelves. Tapping a
 * spine pulls it out: it rises off the shelf and its sleeve shows below.
 */
@Composable
fun RecordShelfPage(
    onOpen: (RankedEntry) -> Unit,
    onPlay: (RankedEntry) -> Unit,
    contentPadding: PaddingValues,
) {
    var albums by remember { mutableStateOf<List<RankedEntry>?>(null) }
    LaunchedEffect(Unit) {
        albums = runCatching { ListeningStats.summary(ReplayPeriod.ALL_TIME).albums }
            .getOrDefault(emptyList())
            .filter { it.browseId != null }
            .take(SHELF_MAX)
    }
    val list = albums
    if (list == null) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(contentPadding).padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.shelf_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    var picked by remember { mutableStateOf(list.first()) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            Text(
                stringResource(R.string.shelf_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }
        // The chosen record's sleeve, kept at the top, the shelves below it.
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onOpen(picked) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = picked.artworkUrl?.artworkAt(CARD_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(84.dp).shadow(8.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)),
                )
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(picked.title, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    picked.subtitle?.let {
                        Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        stringResource(R.string.shelf_plays, picked.plays),
                        color = Accent.Icon,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Box(
                    Modifier.size(48.dp).clip(CircleShape).accentFill(CircleShape).clickable { onPlay(picked) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.play), tint = Accent.OnFill)
                }
            }
        }
        items(list.chunked(SPINES_PER_SHELF)) { shelf ->
            Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(176.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    shelf.forEach { entry ->
                        Spine(
                            entry = entry,
                            raised = entry == picked,
                            onClick = { picked = entry },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(SPINES_PER_SHELF - shelf.size) { Spacer(Modifier.weight(1f)) }
                }
                // The plank.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .height(12.dp)
                        .shadow(6.dp, RoundedCornerShape(3.dp))
                        .clip(RoundedCornerShape(3.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF7A5638), Color(0xFF4A321F)))),
                )
            }
        }
    }
}

/** One record on the shelf, edge on: a slice of its cover, its title down the spine. */
@Composable
private fun Spine(entry: RankedEntry, raised: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val lift by animateDpAsState(if (raised) 0.dp else 24.dp, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "spine")
    Box(
        modifier
            .padding(top = lift)
            .height(176.dp - lift)
            .clip(RoundedCornerShape(3.dp))
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = entry.artworkUrl?.artworkAt(CARD_ART_PX),
            contentDescription = entry.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().background(Color(0xFF333333)),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (raised) 0.25f else 0.45f)))
        Text(
            entry.title.uppercase(),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer { rotationZ = -90f }
                .width(150.dp),
        )
    }
}

private const val SHELF_MAX = 40
private const val SPINES_PER_SHELF = 8
