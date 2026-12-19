package com.lagradost.cloudstream4.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.inter_black
import com.lagradost.cloudstream4.generated.resources.inter_blackitalic
import com.lagradost.cloudstream4.generated.resources.inter_bold
import com.lagradost.cloudstream4.generated.resources.inter_bolditalic
import com.lagradost.cloudstream4.generated.resources.inter_italic
import com.lagradost.cloudstream4.generated.resources.inter_light
import com.lagradost.cloudstream4.generated.resources.inter_lightitalic
import com.lagradost.cloudstream4.generated.resources.inter_medium
import com.lagradost.cloudstream4.generated.resources.inter_mediumitalic
import com.lagradost.cloudstream4.generated.resources.inter_regular
import com.lagradost.cloudstream4.generated.resources.inter_thin
import com.lagradost.cloudstream4.generated.resources.inter_thinitalic
import org.jetbrains.compose.resources.Font

object AppFont {
    val googleSans @Composable get() = FontFamily(
        Font(Res.font.inter_thin, weight = FontWeight.W100, style = FontStyle.Normal),
        Font(Res.font.inter_thinitalic, weight = FontWeight.W100, style = FontStyle.Italic),

        Font(Res.font.inter_light, weight = FontWeight.W300, style = FontStyle.Normal),
        Font(Res.font.inter_lightitalic, weight = FontWeight.W300, style = FontStyle.Italic),

        Font(Res.font.inter_regular, weight = FontWeight.W400, style = FontStyle.Normal),
        Font(Res.font.inter_italic, weight = FontWeight.W400, style = FontStyle.Italic),

        Font(Res.font.inter_medium, weight = FontWeight.W500, style = FontStyle.Normal),
        Font(Res.font.inter_mediumitalic, weight = FontWeight.W500, style = FontStyle.Italic),

        Font(Res.font.inter_bold, weight = FontWeight.W700, style = FontStyle.Normal),
        Font(Res.font.inter_bolditalic, weight = FontWeight.W700, style = FontStyle.Italic),

        Font(Res.font.inter_black, weight = FontWeight.W900, style = FontStyle.Normal),
        Font(Res.font.inter_blackitalic, weight = FontWeight.W900, style = FontStyle.Italic))

    private val defaultTypography = androidx.compose.material3.Typography()
    val typography @Composable get() =
        googleSans.let { fontFamily ->
            val lineHeight = 1.3.em
            Typography(
                displayLarge = defaultTypography.displayLarge.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                displayMedium = defaultTypography.displayMedium.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                displaySmall = defaultTypography.displaySmall.copy(fontFamily = fontFamily, lineHeight = lineHeight),

                headlineLarge = defaultTypography.headlineLarge.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                headlineMedium = defaultTypography.headlineMedium.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                headlineSmall = defaultTypography.headlineSmall.copy(fontFamily = fontFamily, lineHeight = lineHeight),

                titleLarge = defaultTypography.titleLarge.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                titleMedium = defaultTypography.titleMedium.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                titleSmall = defaultTypography.titleSmall.copy(fontFamily = fontFamily, lineHeight = lineHeight),

                bodyLarge = defaultTypography.bodyLarge.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                bodyMedium = defaultTypography.bodyMedium.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                bodySmall = defaultTypography.bodySmall.copy(fontFamily = fontFamily, lineHeight = lineHeight),

                labelLarge = defaultTypography.labelLarge.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                labelMedium = defaultTypography.labelMedium.copy(fontFamily = fontFamily, lineHeight = lineHeight),
                labelSmall = defaultTypography.labelSmall.copy(fontFamily = fontFamily, lineHeight = lineHeight)
            )
        }
}

