package com.ruskcoder.messages.ui.components

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * Whether the conversation is drawn over a photo someone picked for it, rather than over the app's
 * own flat colour and doodle.
 *
 * A photo changes what the Apple conversation is made of. Solid near-black bubbles on a picture read
 * as holes punched through it, so over one they turn to frosted glass — translucent, with the photo
 * blurred behind them — and every bare word beside them goes white with a shadow under it, since no
 * single grey stays legible over both the light and the dark parts of a photograph.
 */
val LocalPhotoWallpaper = compositionLocalOf { false }

/**
 * The photo alone, recorded already blurred, for a bubble to show through itself.
 *
 * One blur for the whole screen, done once, rather than one per bubble: the photo never changes
 * while the conversation is open, so every bubble just replays its own patch of the same blurred
 * picture. Null below API 31, where nothing can blur and the glass is a plain translucent fill.
 */
val LocalWallpaperGlass = compositionLocalOf<ChatBackdrop?> { null }

/** How far the photo is blurred under the glass. */
private val GlassBlur = 28.dp

/** How much of the glass's own colour is laid over the blurred photo. */
const val GLASS_ALPHA = 0.7f

/**
 * The received bubble's glass tint: a dark grey, laid thinly over the shaded photo — see
 * [GlassShade]. Darker than the mid grey it was, which over a bright photo left the bubble pale.
 */
val GlassTheirs = Color(0xFF626266)

/** How much of [GlassTheirs] is laid over the shaded photo. Light, so the photo still decides most of it. */
const val GLASS_THEIRS_ALPHA = 0.4f

/**
 * Laid over the photo under a received bubble before the tint goes on: a translucent black, which
 * scales the photo underneath by what it lets through — a light patch stays fairly light, a dark one
 * goes darker still — so the bubble darkens exactly over the dark parts of the picture. The
 * connectors are drawn the same way.
 *
 * Drawn over rather than multiplied in, which over an opaque photo is the same arithmetic — a black
 * at alpha `a` leaves `1 - a` of what is under it, exactly as a multiply by that grey does. The
 * difference is what it does over anything else. A multiply works on whatever is already in the
 * layer it is drawn into, and a connector is drawn into the row's layer, not the photo's: whenever
 * that layer was an offscreen one — the list's stretch at an overscroll, a row fading in — there
 * was nothing in it to multiply, and the line turned into a flat grey stripe until the layer went
 * away again. A plain translucent black is the same colour in any layer.
 */
val GlassShade = Color.Black.copy(alpha = 0.5f)

/**
 * The shade under a tapback over a photo — heavier than the bubble's, so the reaction reads as a
 * darker thing set down on the message rather than a patch of the same glass.
 */
val TapbackGlassShade = Color.Black.copy(alpha = 0.62f)

/** The shadow under every bare word over a photo. */
val WallpaperTextShadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f)

/** White over a photo, [color] otherwise. For any bare text set beside the bubbles. */
@Composable
fun onWallpaper(color: Color): Color = if (LocalPhotoWallpaper.current) Color.White else color

/** [style] with the photo's text shadow added, where there is a photo. */
@Composable
fun wallpaperTextStyle(style: TextStyle = LocalTextStyle.current): TextStyle =
    if (LocalPhotoWallpaper.current) style.copy(shadow = WallpaperTextShadow) else style

/**
 * Records the photo it is put on, blurred, into [glass] for the bubbles over it — and draws the
 * photo itself sharp, as before. See [LocalWallpaperGlass].
 */
fun Modifier.wallpaperGlassSource(glass: ChatBackdrop?): Modifier {
    if (glass == null) return this
    return this
        .onGloballyPositioned { glass.originInRoot = it.positionInRoot() }
        .drawWithCache {
            val radius = GlassBlur.toPx()
            onDrawWithContent {
                glass.layer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                glass.layer.record { this@onDrawWithContent.drawContent() }
                drawContent()
            }
        }
}

/**
 * Fills [shape] as frosted glass: the photo behind it blurred, darkened by [shade] where one is given
 * (see [GlassShade]), and [fill] laid over that.
 *
 * Drawn behind and unbounded rather than clipped to the node, because the Apple tail hangs below the
 * bubble's box into room kept for it, and anything bounded by the node would cut it off — the same
 * reason [com.ruskcoder.messages.ui.components.bubbles.bubbleSurface] draws rather than borders.
 */
@Composable
fun Modifier.wallpaperGlass(
    fill: Color,
    shape: Shape,
    shade: Color? = null,
    /**
     * A hole to leave in the glass, in the node's own coordinates — the ring a tapback sits in. Asked
     * for while the drawing is cached, so a hole that changes size redraws the glass around it.
     */
    cutout: ((Size, Density) -> Path?)? = null,
): Modifier {
    val glass = LocalWallpaperGlass.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    return this
        .then(if (glass != null) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier)
        .drawWithCache {
            val outline = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
            val hole = cutout?.invoke(size, this@drawWithCache)
            val path = if (hole == null) outline else Path().apply { op(outline, hole, PathOperation.Difference) }
            onDrawBehind {
                if (glass != null) {
                    clipPath(path) {
                        // The recording is in the photo's coordinates; sliding it by the gap between
                        // the two origins puts the patch that is actually behind this shape under it.
                        translate(left = glass.originInRoot.x - origin.x, top = glass.originInRoot.y - origin.y) {
                            drawLayer(glass.layer)
                        }
                    }
                }
                if (shade != null) drawPath(path, shade)
                drawPath(path, fill)
            }
        }
}

/** [fill] at the glass's strength — see [GLASS_ALPHA]. */
fun glassOf(fill: Color): Color = fill.copy(alpha = fill.alpha * GLASS_ALPHA)
