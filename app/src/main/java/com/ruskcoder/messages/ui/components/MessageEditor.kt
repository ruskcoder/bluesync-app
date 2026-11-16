package com.ruskcoder.messages.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.ruskcoder.messages.data.model.BubbleStyle
import com.ruskcoder.messages.data.model.textScale
import com.ruskcoder.messages.ui.components.bubbles.BubbleColors
import com.ruskcoder.messages.ui.components.bubbles.BubbleRowInset
import com.ruskcoder.messages.ui.components.bubbles.useAppleBubbleColors
import com.ruskcoder.messages.ui.components.bubbles.useGoogleBubbleColors
import com.ruskcoder.messages.ui.components.bubbles.useWhatsAppBubbleColors
import com.ruskcoder.messages.ui.theme.LocalSettings
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.ruskcoder.messages.ui.components.bubbles.appleMaxRadius
import kotlin.math.roundToInt

/** The confirm/discard buttons, and the room the field gives up at each end to make space for them. */
private val EditorButton = 38.dp
private val EditorSlot = 48.dp

/** The corner the field starts on — near enough to every style's bubble to pass for it. */
private val FieldStartCorner = 18.dp

/** The bubble's own text inset, which the field matches so the two are the same height. */
private val BubblePaddingH = 12.dp
private val BubblePaddingV = 8.dp

/** The line height the field is set on, in dip at the app's own text scale. */
private const val LINE_DP = 21f

/**
 * How many lines the field grows to before it starts scrolling instead.
 *
 * Past this the box is taller than the message it is standing in and starts pushing the
 * conversation around; a message long enough to need more than a few lines is one you scroll
 * through, the same as you would in the composer.
 */
private const val MAX_LINES = 5

/**
 * The largest corner the field will round to.
 *
 * A stadium is right for one line and wrong for five: at half a tall box's height the radius eats
 * the straight edges and the field comes out as a lozenge. Capped, it opens as a capsule and grows
 * into a rounded rectangle, which is what a message box looks like.
 */
private val FieldMaxCorner = 22.dp

/**
 * Where the bubble a field is standing in for sits inside its row, read live.
 *
 * Lambdas rather than numbers, and read in the field's own layout rather than in composition: the
 * bubble is re-measured on every frame something moves it — new words after a save, the row settling
 * its height — and the field has to land on wherever it actually is, not on where it was the last
 * time the row happened to recompose.
 */
class EditorTarget(
    val left: () -> Float,
    val top: () -> Float,
    val width: () -> Float,
    val height: () -> Float,
)

/**
 * A message being rewritten, in the row it already occupies.
 *
 * Editing deliberately does not lift the message out of the conversation the way the action menu
 * does: an edit is a correction to a message you can already see, so the bubble stays in its run
 * and becomes the field, with a discard on one side and a confirm on the other.
 *
 * It is one shape the whole way. At [progress] 0 the field *is* the bubble — its box, its fill, its
 * corners, its words in the same place — and at 1 it is the send bar's glass stretched across the
 * row. Everything in between is one interpolation of the other, so opening and saving are the same
 * movement run in opposite directions, and the swap with the real bubble at 0 changes nothing but
 * the tail. See [MessageThreadRow] for the two clocks that drive it.
 *
 * Confirm stays off until the words actually differ from the message: saving an edit that changes
 * nothing would still go out as an edit, and mark the message "Edited" for no reason.
 */
@Composable
fun InlineMessageEditor(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    colors: BubbleColors,
    /** 0 at the bubble's shape and colour, 1 as the full-width glass field. */
    progress: () -> Float,
    /** How solid the field is — what the swap with the real bubble runs on. */
    ink: () -> Float,
    /** The bubble being stood in for, which is where the field starts and ends. */
    target: EditorTarget,
    mine: Boolean,
    /** Whether the draft differs from the message — the only state a save means anything in. */
    canConfirm: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val scale = LocalSettings.current.textScale()
    val keyboard = LocalSoftwareKeyboardController.current
    val apple = LocalSettings.current.bubbleType == BubbleStyle.APPLE
    // Read here, in the editor's own composition, for the things only composition can change — the
    // colours and the corner. The row around it never reads the clock, so a frame of the morph
    // recomposes this field and nothing else.
    val m = progress()
    var fieldHeightPx by remember { mutableIntStateOf(0) }
    val halfHeight = with(density) { (fieldHeightPx / 2f).toDp() }
    // The corner the bubble itself is drawn with, so the field starts and ends on it exactly: the
    // Apple bubble's cap, which a one-line bubble's half-height undercuts, and for the other styles
    // a corner near enough to theirs.
    val bubbleCorner = if (apple) appleMaxRadius(scale) else FieldStartCorner
    val corner = if (fieldHeightPx > 0) {
        lerp(bubbleCorner, FieldMaxCorner, m).coerceAtMost(halfHeight)
    } else {
        bubbleCorner
    }
    val shape = RoundedCornerShape(corner)
    // Room for a few lines, then the field keeps its size and scrolls what it cannot show — unless
    // the message itself is longer than that, in which case the field is as tall as the bubble, or
    // the two would not be the same shape at the moment one hands over to the other.
    val linesHeight = BubblePaddingV * 2 + (LINE_DP * scale * MAX_LINES).dp
    val maxHeight = maxOf(linesHeight, with(density) { target.height().toDp() })

    val glassInk = if (composerGlassIsDark()) Color.White else MaterialTheme.colorScheme.onSurface
    val textColor = androidx.compose.ui.graphics.lerp(colors.text, glassInk, m)

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // Back belongs to the field while the field is up — after the keyboard, which takes the first
    // press for itself the way it does everywhere else.
    BackHandler { keyboard?.hide(); onCancel() }

    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            EditorAction(
                icon = Icons.Rounded.Close,
                description = "Discard changes",
                fill = MaterialTheme.colorScheme.surfaceVariant,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { keyboard?.hide(); onCancel() },
            )
            EditorAction(
                icon = Icons.Rounded.Check,
                description = "Save edit",
                fill = if (canConfirm) colors.background else MaterialTheme.colorScheme.surfaceVariant,
                tint = if (canConfirm) colors.text else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                enabled = canConfirm,
                onClick = { keyboard?.hide(); onConfirm() },
            )
            Box(
                modifier = Modifier
                    .heightIn(max = maxHeight)
                    .graphicsLayer { alpha = ink() }
                    .onSizeChanged { fieldHeightPx = it.height },
            ) {
                // Never the conversation's own recording. The field is *in* the conversation, so
                // glass sampling that recording drew the recording into itself, without end, and
                // took the renderer down with a stack overflow. What is actually behind the field is
                // the wallpaper — the bubble it stands in for is hidden under it — so the wallpaper's
                // own recording, which holds the photo and nothing drawn over it, is the true glass.
                // With no photo there is nothing to blur, and the bar's flat film is what the glass
                // would have come out as anyway.
                CompositionLocalProvider(LocalChatBackdrop provides LocalWallpaperGlass.current) {
                    ComposerGlass(shape = shape, modifier = Modifier.matchParentSize()) {}
                }
                // The bubble's own fill, laid over the glass and thinning as the field opens. At 0
                // it hides the glass entirely and the field is the bubble's colour; at 1 it is gone.
                // A cross-fade between the two materials rather than a blend of two colours, since
                // one of them is a blur.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(shape)
                        .background(colors.background.copy(alpha = colors.background.alpha * (1f - m))),
                )
                // The bubble's own padding, to the dip, and its own text style: the words have to
                // be where the bubble's words are at the moment the two trade places.
                Box(modifier = Modifier.padding(horizontal = BubblePaddingH, vertical = BubblePaddingV)) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        textStyle = LocalTextStyle.current.merge(
                            TextStyle(
                                color = textColor,
                                fontSize = (16 * scale).sp,
                                lineHeight = (21 * scale).sp,
                            ),
                        ),
                        // Fades with the glass: a caret blinking in a field that is turning back
                        // into a sent message says it is still being typed into.
                        cursorBrush = SolidColor(colors.background.copy(alpha = ((m - 0.5f) * 2f).coerceIn(0f, 1f))),
                        // The keyboard's own key is a return, the way it is in the send bar: saving
                        // is the check's job, and a message can have more than one line.
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Default,
                        ),
                        // No `singleLine`: the field wraps, grows with the text until its ceiling,
                        // and its own scroller takes over from there.
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val p = progress()
        val rowWidth = constraints.maxWidth
        val inset = BubbleRowInset.toPx()
        val slot = EditorSlot.toPx()
        // Full width: the row less its margins, less a button's slot at each end.
        val fullLeft = inset + slot
        val fullWidth = (rowWidth - 2 * (inset + slot)).coerceAtLeast(1f)
        // The bubble, where it has been measured. Until then a guess at its edge, which only ever
        // stands for the frame before the first measurement lands.
        val measured = target.width() > 0f
        val bubbleWidth = if (measured) target.width() else fullWidth * 0.7f
        val bubbleLeft = when {
            measured -> target.left()
            mine -> rowWidth - inset - bubbleWidth
            else -> inset
        }
        val width = (bubbleWidth + (fullWidth - bubbleWidth) * p).roundToInt().coerceAtLeast(1)
        val left = (bubbleLeft + (fullLeft - bubbleLeft) * p).roundToInt()
        val top = target.top().roundToInt().coerceAtLeast(0)

        val field = measurables[2].measure(
            constraints.copy(minWidth = width, maxWidth = width, minHeight = 0),
        )
        val discard = measurables[0].measure(Constraints())
        val confirm = measurables[1].measure(Constraints())
        // As tall as the field and no taller. The buttons are a dip taller than a one-line field
        // and hang that dip above it rather than growing the row: a row that changed height when
        // its buttons arrived nudged the whole conversation as the edit opened.
        layout(rowWidth, top + field.height) {
            field.place(left, top)
            // Bottom-aligned, not centred. On one line the two are the same place; on five, a
            // button floating at the middle of a tall box has nothing to do with it.
            val buttonTop = top + field.height - discard.height
            // The buttons belong to the field, so they wait for it: nothing appears at the ends
            // until the stretch has opened somewhere for them, and they are gone again before the
            // field has closed back over where they stood.
            val appear: GraphicsLayerScope.() -> Unit = {
                val b = ((progress() - 0.45f) / 0.55f).coerceIn(0f, 1f)
                alpha = b * ink()
                scaleX = 0.6f + 0.4f * b
                scaleY = 0.6f + 0.4f * b
            }
            discard.placeWithLayer(inset.roundToInt(), buttonTop, layerBlock = appear)
            confirm.placeWithLayer(rowWidth - inset.roundToInt() - confirm.width, buttonTop, layerBlock = appear)
        }
    }
}

/** Bubble fill and ink for whichever style the conversation is drawn in. */
@Composable
fun activeBubbleColors(mine: Boolean): BubbleColors {
    // All three are called unconditionally — they're composables — and the active style picks the
    // winner, the same way the tombstone bubble does it.
    val whatsapp = useWhatsAppBubbleColors(mine)
    val google = useGoogleBubbleColors(mine)
    val apple = useAppleBubbleColors(mine)
    return when (LocalSettings.current.bubbleType) {
        BubbleStyle.WHATSAPP -> whatsapp
        BubbleStyle.GOOGLE -> google
        BubbleStyle.APPLE -> apple
    }
}

/** The draft a row starts an edit with: the message as it stands, caret at the end of it. */
fun editorDraft(text: String): TextFieldValue = TextFieldValue(text, TextRange(text.length))

/** One of the field's two answers: a round button, sized to sit inside the row it flanks. */
@Composable
private fun EditorAction(
    icon: ImageVector,
    description: String,
    fill: Color,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(EditorButton)
            .clip(RoundedCornerShape(EditorButton / 2))
            .background(fill)
            .clickable(enabled = enabled, onClick = onClick, onClickLabel = description),
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(20.dp))
    }
}
