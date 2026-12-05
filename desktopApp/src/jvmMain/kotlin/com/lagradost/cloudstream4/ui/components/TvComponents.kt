package com.lagradost.cloudstream4.ui.components

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.ui.theme.LocalPrimaryColor

/**
 * Reusable Desktop modifier combining Mouse Hover and Keyboard Focus to authentically
 * emulate the CloudStream Android TV focus outline (@drawable/outline.xml).
 */
@Composable
fun Modifier.tvHoverFocusable(
    shape: Shape = CsDimens.shape,
    borderWidth: Dp = 2.dp,
    borderColor: Color = CsColors.whiteOutline,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    addFocusable: Boolean = false,
): Modifier {
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    return this
        .pointerHoverIcon(PointerIcon.Hand)
        .then(
            if (isActive) {
                Modifier.border(borderWidth, borderColor, shape)
            } else {
                Modifier
            }
        )
        .then(
            if (addFocusable) {
                Modifier.focusable(interactionSource = interactionSource)
            } else {
                Modifier
            }
        )
}

/**
 * Authentic CloudStream TV Button (matches player_button_tv_attr.xml).
 * When unhovered: Translucent glass background with white text.
 * When hovered/focused: Solid white background with black text.
 */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    isPrimary: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val activePrimary = LocalPrimaryColor.current
    val defaultBg = if (isPrimary) activePrimary else CsColors.whiteAttr20
    val activeBg = CsColors.white
    val bgColor by animateColorAsState(if (isActive) activeBg else defaultBg, tween(120))

    val defaultTextColor = CsColors.textColor
    val activeTextColor = Color.Black
    val textColor by animateColorAsState(if (isActive) activeTextColor else defaultTextColor, tween(120))

    val borderColor = if (isActive) CsColors.whiteOutline else Color.Transparent

    Box(
        modifier = modifier
            .height(40.dp)
            .clip(CsDimens.shape)
            .background(bgColor)
            .border(2.dp, borderColor, CsDimens.shape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = {
                    println("[TvButton] Clicked: '$text'")
                    onClick()
                }
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                icon()
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = text,
                color = textColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * Authentic CloudStream TV Filter Chip (tvtypes_chips.xml / ChipFilled).
 */
@Composable
fun TvChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    badgeCount: Int? = null,
    focusRequester: FocusRequester? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val bgColor = when {
        selected -> CsColors.white
        isActive -> CsColors.whiteAttr40
        else -> CsColors.whiteAttr20
    }
    val textColor = if (selected) Color.Black else CsColors.textColor

    val borderColor = when {
        isFocused && selected -> CsColors.colorPrimary
        isFocused -> CsColors.whiteOutline
        isHovered -> CsColors.whiteOutline
        else -> Color.Transparent
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(CsDimens.pillShape)
            .background(bgColor)
            .border(if (isFocused && selected) 2.5.dp else 2.dp, borderColor, CsDimens.pillShape)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = text,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
            if (count != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "($count)",
                    color = if (selected) Color(0xFF555555) else CsColors.grayTextColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal
                )
            }
            if (badgeCount != null && badgeCount > 0) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) CsColors.colorPrimary else CsColors.colorPrimary.copy(alpha = 0.9f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$badgeCount",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

/**
 * Authentic CloudStream Metadata Badges (Quality, Dub, Sub, Rating).
 */
@Composable
fun TvBadge(
    text: String,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    textColor: Color = Color.White,
) {
    Box(
        modifier = modifier
            .clip(CsDimens.smallShape)
            .background(backgroundColor)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/**
 * Authentic TV Confirmation Modal Dialog for Destructive Actions.
 * Stylized with boxItemBackground, rounded corners, and clear Confirm / Cancel buttons.
 */
@Composable
fun TvConfirmationDialog(
    title: String,
    message: String,
    confirmText: String = "Confirm",
    cancelText: String = "Cancel",
    isDestructive: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = Color.White
            )
        },
        text = {
            Text(
                text = message,
                fontSize = 13.sp,
                color = CsColors.grayTextColor,
                lineHeight = 20.sp
            )
        },
        confirmButton = {
            TvButton(
                text = confirmText,
                isPrimary = isDestructive,
                onClick = {
                    onConfirm()
                    onDismiss()
                }
            )
        },
        dismissButton = {
            TvButton(
                text = cancelText,
                onClick = onDismiss
            )
        },
        containerColor = CsColors.boxItemBackground,
        shape = CsDimens.shape
    )
}
