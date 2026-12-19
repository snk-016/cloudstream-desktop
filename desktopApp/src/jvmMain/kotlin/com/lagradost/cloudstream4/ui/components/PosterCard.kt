package com.lagradost.cloudstream4.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.ui.theme.CsGradients

/**
 * Authentic CloudStream Android TV Poster Card (matches home_result_grid.xml).
 * Full-bleed poster artwork, overlaid bottom title shadow, authentic badges,
 * and mouse hover / TV focus 2dp white outline.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PosterCard(
    item: SearchResponse,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp = CsDimens.posterWidth,
    centerOverlay: (@Composable () -> Unit)? = null,
    progressFraction: Float? = null,
    lastEpisodeKey: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.03f else 1.0f,
        animationSpec = tween(durationMillis = 120)
    )

    androidx.compose.foundation.TooltipArea(
        tooltip = {
            Text(item.name, color = Color.White, modifier = Modifier.background(Color(0xff20222a)).padding(8.dp))
        }, delayMillis = 550
    ) {
    Box(
        modifier = modifier
            .width(cardWidth)
            .aspectRatio(2f / 3f)
            .scale(scale)
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .then(
                if (isFocused) {
                    Modifier.border(2.5.dp, CsColors.colorPrimary, CsDimens.shape)
                } else if (isActive) {
                    Modifier.border(2.dp, CsColors.whiteOutline, CsDimens.shape)
                } else {
                    Modifier.border(1.dp, Color(0x22FFFFFF), CsDimens.shape)
                }
            )
            .focusable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF20222A)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = item.name, maxLines = 4, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(10.dp),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        // Full Bleed Poster Image
        if (!item.posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.posterUrl,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

        }

        // Center Overlay (e.g. Continue Watching Play underlay / progress indicator)
        if (centerOverlay != null) {
            Box(
                modifier = Modifier.align(Alignment.Center)
            ) {
                centerOverlay()
            }
        }

        // Title Shadow Gradient Overlay (authentic @drawable/title_shadow)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(65.dp)
                .align(Alignment.BottomCenter)
                .background(CsGradients.titleShadow)
        )

        // Top Badges (Quality, Dub, Sub, Rating)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            // Quality / Type Badge on Top-Left
            val qualityText = item.quality?.name
            val typeText = item.type?.name
            val leftBadge = qualityText ?: typeText
            if (!leftBadge.isNullOrBlank()) {
                TvBadge(
                    text = leftBadge,
                    backgroundColor = CsColors.typeColorBg
                )
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            // Dub / Sub / Rating Badges on Top-Right
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                // If anime response has dub/sub counts
                if (item is AnimeSearchResponse) {
                    if (item.dubStatus?.contains(DubStatus.Dubbed) == true) {
                        TvBadge(text = "DUB", backgroundColor = CsColors.dubColorBg)
                    }
                    if (item.dubStatus?.contains(DubStatus.Subbed) == true) {
                        TvBadge(text = "SUB", backgroundColor = CsColors.subColorBg)
                    }
                }

                // Star Rating or Score
                item.score?.let { score ->
                    val scoreDouble = (score.toDouble(10) * 10).toInt() / 10.0
                    Row(
                        modifier = Modifier
                            .clip(CsDimens.smallShape)
                            .background(Color(0xCC000000))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvIcons.Star(size = 10.dp)
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "$scoreDouble",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Title Text at the Bottom
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            lastEpisodeKey?.let { key ->
                Regex("s([0-9]+)e([0-9]+)").matchEntire(key)?.destructured?.let { (season, episode) ->
                    if (episode != "0") TvBadge(
                        text = if (season == "0") "E$episode" else "S${season}E$episode",
                        backgroundColor = CsColors.colorPrimary
                    )
                }
            }
            Text(
                text = item.name,
                color = CsColors.textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start
            )
            Text(
                text = item.apiName,
                color = CsColors.grayTextColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start
            )
        }

        // Continue Watching Progress Bar (authentic subtle red indicator along bottom edge)
        if (progressFraction != null && progressFraction > 0.0f) {
            val clampedFraction = progressFraction.coerceIn(0.0f, 1.0f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .align(Alignment.BottomCenter)
                    .background(Color(0x99000000))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(clampedFraction)
                        .fillMaxHeight()
                        .background(CsColors.watchProgressRed)
                )
            }
        }
    }
    }
}
