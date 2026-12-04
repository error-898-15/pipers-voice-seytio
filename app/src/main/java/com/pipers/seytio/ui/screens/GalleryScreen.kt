package com.pipers.seytio.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.pipers.seytio.data.GalleryVideoItem
import com.pipers.seytio.ui.components.LiquidGlassSurface
import com.pipers.seytio.ui.theme.SeytioColors

@Composable
fun GalleryScreen(
    videos: List<GalleryVideoItem>,
    voicePackInstalled: Boolean,
    onVideoClick: (GalleryVideoItem) -> Unit,
    onOpenVoicePack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SeytioColors.Canvas)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Pipers Voice Seytio",
                    style = MaterialTheme.typography.headlineMedium,
                    color = SeytioColors.TextPrimary
                )
                Text(
                    text = "${videos.size} gallery videos · Hindi Offline Dub",
                    style = MaterialTheme.typography.labelMedium,
                    color = SeytioColors.TextSecondary
                )
            }
            LiquidGlassSurface(
                cornerRadius = 16.dp,
                modifier = Modifier.clickable { onOpenVoicePack() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Voices",
                        tint = if (voicePackInstalled) SeytioColors.ReadyEmerald else SeytioColors.AccentIce,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (voicePackInstalled) "Voices Ready" else "Get Voices",
                        style = MaterialTheme.typography.labelMedium,
                        color = SeytioColors.TextPrimary
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        if (videos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No videos found in gallery yet.",
                    color = SeytioColors.TextSecondary
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 164.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                items(videos, key = { it.id }) { video ->
                    LiquidGlassSurface(
                        cornerRadius = 20.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onVideoClick(video) }
                    ) {
                        Column {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                            ) {
                                AsyncImage(
                                    model = video.uri,
                                    contentDescription = video.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color(0xB3090B0F))
                                            )
                                        )
                                )
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(36.dp)
                                )
                                Text(
                                    text = formatDuration(video.durationMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(10.dp)
                                )
                            }
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = video.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = SeytioColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${video.width}×${video.height} · ${video.sizeBytes / (1024 * 1024)} MB",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = SeytioColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%d:%02d".format(min, sec)
}
