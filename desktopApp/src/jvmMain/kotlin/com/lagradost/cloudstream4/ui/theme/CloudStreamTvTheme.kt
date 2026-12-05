package com.lagradost.cloudstream4.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val LocalPrimaryColor = staticCompositionLocalOf { CsColors.colorPrimary }

/**
 * Authentic CloudStream Android TV Palette & Design System Constants.
 * Direct 1:1 mapping to app/src/main/res/values/colors.xml and dimens.xml.
 */
object CsColors {
    val primaryBlackBackground = Color(0xFF111111) // Main root dark background
    val primaryGrayBackground  = Color(0xFF2B2C30) // Surface / NavRail / Search box
    val boxItemBackground      = Color(0xFF161616) // Content cards & episode items
    val iconGrayBackground     = Color(0xFF1C1C20) // Surface dividers / icon backgrounds
    
    val textColor              = Color(0xFFE9EAEE) // Primary white/light text
    val grayTextColor          = Color(0xFF9BA0A4) // Secondary subtitle & meta text
    
    val colorPrimary           = Color(0xFF3D50FA) // CloudStream signature blue
    val colorAccent            = Color(0xFF3B65F5) // Hover & focus accent
    val colorOngoing           = Color(0xFFF53B66) // Sub / Ongoing pink badge
    
    val dubColorBg             = Color(0xFF3B65F5) // Dub blue badge
    val subColorBg             = Color(0xFFF53B66) // Sub pink/red badge
    val typeColorBg            = Color(0xFF3700B3) // Deep purple quality badge
    val ratingAmber            = Color(0xFFFFB800) // Star rating color
    
    val white                  = Color(0xFFFFFFFF)
    val whiteAttr20            = Color(0x33FFFFFF) // Unfocused TV button glass background
    val whiteAttr40            = Color(0x66FFFFFF)
    val whiteOutline           = Color(0xFFFFFFFF) // 2dp TV focus & hover border
    
    // Status colors for desktop extension compatibility
    val statusReadyGreen       = Color(0xFF2E7D32)
    val statusAndroidAmber     = Color(0xFFF57C00)
    val statusIncompatibleRed  = Color(0xFFD32F2F)
    val watchProgressRed       = Color(0xFFE50914) // Authentic CloudStream red watch progress indicator
}

object CsDimens {
    val cornerRadius = 10.dp
    val navRailWidth = 68.dp
    
    // Standard authentic CloudStream poster dimensions (approx 1:1.5 ratio)
    val posterWidth  = 134.dp
    val posterHeight = 200.dp
    val cardSpacing  = 12.dp
    
    val shape = RoundedCornerShape(cornerRadius)
    val smallShape = RoundedCornerShape(6.dp)
    val pillShape = RoundedCornerShape(20.dp)
}

object CsGradients {
    val titleShadow = Brush.verticalGradient(
        0.0f to Color.Transparent,
        0.4f to Color(0x66000000),
        1.0f to Color(0xEE000000)
    )

    val backgroundShadow = Brush.verticalGradient(
        0.0f to Color.Transparent,
        0.6f to Color(0xAA111111),
        1.0f to CsColors.primaryBlackBackground
    )

    val heroGradient = Brush.horizontalGradient(
        0.0f to CsColors.primaryBlackBackground.copy(alpha = 0.95f),
        0.45f to CsColors.primaryBlackBackground.copy(alpha = 0.80f),
        0.80f to CsColors.primaryBlackBackground.copy(alpha = 0.25f),
        1.0f to Color.Transparent
    )

    val heroBottomGradient = Brush.verticalGradient(
        0.0f to Color.Transparent,
        0.6f to Color(0x88000000),
        1.0f to CsColors.primaryBlackBackground
    )
}
