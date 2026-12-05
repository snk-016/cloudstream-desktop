package com.lagradost.cloudstream4.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.arrow_back
import com.lagradost.cloudstream4.generated.resources.check
import com.lagradost.cloudstream4.generated.resources.close
import com.lagradost.cloudstream4.generated.resources.cloud_2
import com.lagradost.cloudstream4.generated.resources.delete_24px
import com.lagradost.cloudstream4.generated.resources.extension_24px
import com.lagradost.cloudstream4.generated.resources.folder_24px
import com.lagradost.cloudstream4.generated.resources.home_icon_filled_24
import com.lagradost.cloudstream4.generated.resources.home_icon_outline_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_bookmark_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_bookmark_border_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_keyboard_arrow_down_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_keyboard_arrow_left_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_keyboard_arrow_right_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_star_24
import com.lagradost.cloudstream4.generated.resources.ic_baseline_tune_24
import com.lagradost.cloudstream4.generated.resources.ic_cloudstream_monochrome
import com.lagradost.cloudstream4.generated.resources.ic_outline_account_circle_24
import com.lagradost.cloudstream4.generated.resources.ic_refresh
import com.lagradost.cloudstream4.generated.resources.library_icon
import com.lagradost.cloudstream4.generated.resources.library_icon_filled
import com.lagradost.cloudstream4.generated.resources.netflix_download
import com.lagradost.cloudstream4.generated.resources.netflix_pause
import com.lagradost.cloudstream4.generated.resources.netflix_play
import com.lagradost.cloudstream4.generated.resources.pin_ic
import com.lagradost.cloudstream4.generated.resources.round_keyboard_arrow_up_24
import com.lagradost.cloudstream4.generated.resources.search_icon
import com.lagradost.cloudstream4.generated.resources.settings_icon_filled
import com.lagradost.cloudstream4.generated.resources.settings_icon_outline
import com.lagradost.cloudstream4.ui.theme.CsColors
import org.jetbrains.compose.resources.painterResource

/**
 * Authentic vector iconography for CloudStream TV Desktop.
 * Powered by upstream Android TV XML vector drawables via Compose Multiplatform.
 */
object TvIcons {

    @Composable
    fun Home(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp,
        filled: Boolean = false
    ) {
        val res = if (filled) Res.drawable.home_icon_filled_24 else Res.drawable.home_icon_outline_24
        Icon(
            painter = painterResource(res),
            contentDescription = "Home",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Search(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.search_icon),
            contentDescription = "Search",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Library(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp,
        filled: Boolean = false
    ) {
        val res = if (filled) Res.drawable.library_icon_filled else Res.drawable.library_icon
        Icon(
            painter = painterResource(res),
            contentDescription = "Library",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Extensions(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.extension_24px),
            contentDescription = "Extensions",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Settings(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp,
        filled: Boolean = false
    ) {
        val res = if (filled) Res.drawable.settings_icon_filled else Res.drawable.settings_icon_outline
        Icon(
            painter = painterResource(res),
            contentDescription = "Settings",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Download(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.netflix_download),
            contentDescription = "Download",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Play(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.netflix_play),
            contentDescription = "Play",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Pause(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.netflix_pause),
            contentDescription = "Pause",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Back(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 22.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.arrow_back),
            contentDescription = "Back",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Tune(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_baseline_tune_24),
            contentDescription = "Tune",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Refresh(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_refresh),
            contentDescription = "Refresh",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Star(
        modifier: Modifier = Modifier,
        color: Color = CsColors.ratingAmber,
        size: Dp = 16.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_baseline_star_24),
            contentDescription = "Star",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun CloudStreamLogo(
        modifier: Modifier = Modifier,
        size: Dp = 32.dp,
        monochrome: Boolean = false,
        tint: Color = Color.White
    ) {
        if (monochrome) {
            Icon(
                painter = painterResource(Res.drawable.ic_cloudstream_monochrome),
                contentDescription = "CloudStream",
                tint = tint,
                modifier = modifier.size(size)
            )
        } else {
            Image(
                painter = painterResource(Res.drawable.cloud_2),
                contentDescription = "CloudStream",
                modifier = modifier.size(size)
            )
        }
    }

    @Composable
    fun Close(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.close),
            contentDescription = "Close",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Folder(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.folder_24px),
            contentDescription = "Folder",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Trash(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.delete_24px),
            contentDescription = "Delete",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Check(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.check),
            contentDescription = "Check",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Person(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_outline_account_circle_24),
            contentDescription = "Person",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun ChevronDown(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_baseline_keyboard_arrow_down_24),
            contentDescription = "Chevron Down",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun ChevronUp(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.round_keyboard_arrow_up_24),
            contentDescription = "Chevron Up",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun ChevronLeft(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_baseline_keyboard_arrow_left_24),
            contentDescription = "Chevron Left",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun ChevronRight(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_baseline_keyboard_arrow_right_24),
            contentDescription = "Chevron Right",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Bookmark(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 20.dp,
        filled: Boolean = false
    ) {
        val res = if (filled) Res.drawable.ic_baseline_bookmark_24 else Res.drawable.ic_baseline_bookmark_border_24
        Icon(
            painter = painterResource(res),
            contentDescription = "Bookmark",
            tint = color,
            modifier = modifier.size(size)
        )
    }

    @Composable
    fun Pin(
        modifier: Modifier = Modifier,
        color: Color = Color.White,
        size: Dp = 18.dp
    ) {
        Icon(
            painter = painterResource(Res.drawable.pin_ic),
            contentDescription = "Pin",
            tint = color,
            modifier = modifier.size(size)
        )
    }
}
