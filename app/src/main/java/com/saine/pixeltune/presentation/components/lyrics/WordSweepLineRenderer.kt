package com.saine.pixeltune.presentation.components.lyrics

import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.saine.pixeltune.data.model.LyricsVisualTier
import com.saine.pixeltune.data.model.SyncedLine
import com.saine.pixeltune.data.model.SyncedWord
import com.saine.pixeltune.data.model.WordSweepStyle
import com.saine.pixeltune.presentation.components.sanitizeLyricLineText
import com.saine.pixeltune.presentation.components.sanitizeSyncedWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Bidi
import kotlin.math.ceil
import kotlin.math.max

/**
 * Draw-phase Apple Music-style lyric line renderer supporting:
 * - Feathered left-to-right (and RTL right-to-left) gradient sweep ([WordSweepStyle.SMOOTH],
 *   [WordSweepStyle.SHARP], [WordSweepStyle.KARAOKE]) with constant font weight (zero reflow)
 * - Word/syllable emphasis spring lift and grouped `wordGroup` scale pulse
 * - `ALPHA_8` blurred glow mask bloom in [LyricsVisualTier.EXPRESSIVE]
 * - Duet alignment (`v1` left, `v2` right, `v1000`/`v2000` centered) & tucked background vocals
 * - Optional section label (`songPart`), translation, and romanization sublines
 * - Clean line-sync fallback when word timings are absent or degenerate
 */
@Composable
fun WordSweepLineRenderer(
    line: SyncedLine,
    nextLineStartMs: Int,
    positionProvider: () -> Long,
    isCurrentLine: Boolean,
    isPastLine: Boolean,
    effectiveTier: LyricsVisualTier,
    wordSweepStyle: WordSweepStyle,
    showTranslation: Boolean,
    showRomanization: Boolean,
    showDuetAlignment: Boolean,
    isBrowsing: Boolean,
    textStyle: TextStyle,
    litColor: Color,
    dimColor: Color,
    glowCache: LyricsGlyphMaskCache,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val alignCentered = showDuetAlignment && line.isCentered
    val alignEnd = showDuetAlignment && line.isDuet && !alignCentered
    val horizontalAlignment = when {
        alignCentered -> Alignment.CenterHorizontally
        alignEnd -> Alignment.End
        else -> Alignment.Start
    }
    val textAlign = when {
        alignCentered -> TextAlign.Center
        alignEnd -> TextAlign.End
        else -> TextAlign.Start
    }

    val isBg = line.isBackground
    // Constant font weight prevents horizontal reflow while singing.
    val primaryStyle = remember(textStyle, isBg, textAlign) {
        val baseSize = textStyle.fontSize
        val baseLineHeight = textStyle.lineHeight
        textStyle.copy(
            fontWeight = if (isBg) FontWeight.SemiBold else FontWeight.Bold,
            fontSize = if (isBg) baseSize * 0.78f else baseSize,
            lineHeight = if (isBg) baseLineHeight * 0.8f else baseLineHeight,
            textAlign = textAlign
        )
    }

    val hasWordTimings = remember(line) { line.hasTrueWordTimings() }
    val sanitizedWords = remember(line.words, hasWordTimings) {
        if (hasWordTimings) {
            line.words?.let(::sanitizeSyncedWords).orEmpty()
        } else {
            emptyList()
        }
    }
    val sanitizedLineText = remember(line.line) { sanitizeLyricLineText(line.line) }
    val lineEndMs = remember(line, nextLineStartMs) {
        val effectiveEnd = line.effectiveEndTimeMs()?.toLong()
        val nextStart = nextLineStartMs.toLong()
        val lastWordStart = sanitizedWords.maxOfOrNull { it.time.toLong() } ?: line.time.toLong()
        max(max(effectiveEnd ?: nextStart, nextStart), lastWordStart + 120L)
    }

    val resolvedRomanization = remember(line, sanitizedWords, showRomanization) {
        if (!showRomanization) null
        else line.romanization?.takeIf { it.isNotBlank() }
            ?: sanitizedWords.mapNotNull { it.romanization?.takeIf(String::isNotBlank) }
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" ")
    }
    val resolvedTranslation = remember(line.translation, showTranslation) {
        if (!showTranslation) null else line.translation?.takeIf { it.isNotBlank() }
    }

    val horizontalStartPad = if (isBg && !alignCentered && !alignEnd) 12.dp else 0.dp
    val horizontalEndPad = if (isBg && alignEnd) 12.dp else 0.dp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(
                start = horizontalStartPad,
                end = horizontalEndPad,
                top = if (isBg) 2.dp else 8.dp,
                bottom = if (isBg) 6.dp else 8.dp
            ),
        horizontalAlignment = horizontalAlignment
    ) {
        // Optional section marker (Verse / Chorus / Bridge)
        val songPart = line.songPart?.takeIf { it.isNotBlank() }
        if (songPart != null) {
            Text(
                text = songPart.uppercase(),
                style = primaryStyle.copy(
                    fontSize = textStyle.fontSize * 0.44f,
                    lineHeight = textStyle.fontSize * 0.56f,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = textStyle.letterSpacing
                ),
                color = litColor.copy(alpha = 0.5f),
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        if (hasWordTimings && sanitizedWords.isNotEmpty()) {
            WordSweepCanvas(
                words = sanitizedWords,
                lineStartMs = line.time.toLong(),
                lineEndMs = lineEndMs,
                positionProvider = positionProvider,
                isCurrentLine = isCurrentLine,
                isPastLine = isPastLine,
                isBackground = isBg,
                isBrowsing = isBrowsing,
                alignCentered = alignCentered,
                alignEnd = alignEnd,
                effectiveTier = effectiveTier,
                wordSweepStyle = wordSweepStyle,
                textStyle = primaryStyle,
                litColor = litColor,
                dimColor = dimColor,
                glowCache = glowCache
            )
        } else {
            val resolvedColor = when {
                isCurrentLine -> litColor
                isBrowsing -> litColor.copy(alpha = 0.72f)
                isPastLine -> dimColor.copy(alpha = dimColor.alpha * 0.85f)
                else -> dimColor
            }
            Text(
                text = sanitizedLineText,
                style = primaryStyle,
                color = if (isBg && !isCurrentLine) resolvedColor.copy(alpha = resolvedColor.alpha * 0.82f) else resolvedColor,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (!resolvedRomanization.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = resolvedRomanization,
                style = primaryStyle.copy(
                    fontSize = textStyle.fontSize * 0.58f,
                    lineHeight = textStyle.fontSize * 0.72f,
                    fontWeight = FontWeight.Medium,
                    textAlign = textAlign
                ),
                color = (if (isCurrentLine) litColor else dimColor).copy(
                    alpha = if (isCurrentLine) 0.72f else 0.45f
                ),
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (!resolvedTranslation.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = resolvedTranslation,
                style = primaryStyle.copy(
                    fontSize = textStyle.fontSize * 0.62f,
                    lineHeight = textStyle.fontSize * 0.78f,
                    fontWeight = FontWeight.Normal,
                    textAlign = textAlign
                ),
                color = (if (isCurrentLine) litColor else dimColor).copy(
                    alpha = if (isCurrentLine) 0.78f else 0.48f
                ),
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun WordSweepCanvas(
    words: List<SyncedWord>,
    lineStartMs: Long,
    lineEndMs: Long,
    positionProvider: () -> Long,
    isCurrentLine: Boolean,
    isPastLine: Boolean,
    isBackground: Boolean,
    isBrowsing: Boolean,
    alignCentered: Boolean,
    alignEnd: Boolean,
    effectiveTier: LyricsVisualTier,
    wordSweepStyle: WordSweepStyle,
    textStyle: TextStyle,
    litColor: Color,
    dimColor: Color,
    glowCache: LyricsGlyphMaskCache
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val textSizePx = with(density) { textStyle.fontSize.toPx() }.coerceAtLeast(12f)
        val lineHeightFallbackPx = with(density) { textStyle.lineHeight.toPx() }.coerceAtLeast(textSizePx * 1.25f)
        val glowBlurPx = with(density) { 10.dp.toPx() }
        val maxLiftPx = with(density) {
            when (effectiveTier) {
                LyricsVisualTier.EXPRESSIVE -> if (isBackground) 2.2.dp.toPx() else 3.8.dp.toPx()
                LyricsVisualTier.BALANCED -> if (isBackground) 1.5.dp.toPx() else 2.4.dp.toPx()
                LyricsVisualTier.LITE -> 0f
            }
        }
        val topBreathPadPx = with(density) {
            if (effectiveTier == LyricsVisualTier.LITE) 0f else 5.dp.toPx()
        }
        val bottomBreathPadPx = with(density) {
            if (effectiveTier == LyricsVisualTier.LITE) 0f else 4.dp.toPx()
        }

        val layout = remember(words, lineStartMs, lineEndMs, textStyle, maxWidthPx, alignCentered, alignEnd, lineHeightFallbackPx) {
            buildWrappedWordLayout(
                words = words,
                lineStartMs = lineStartMs,
                lineEndMs = lineEndMs,
                textMeasurer = textMeasurer,
                textStyle = textStyle,
                maxWidthPx = maxWidthPx,
                alignCentered = alignCentered,
                alignEnd = alignEnd,
                lineHeightFallbackPx = lineHeightFallbackPx
            )
        }

        val glowTypeface = remember(isBackground) {
            if (isBackground) Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            else Typeface.DEFAULT_BOLD
        }

        // Prewarm ALPHA_8 glow masks strictly for EXPRESSIVE active/upcoming line.
        LaunchedEffect(isCurrentLine, layout, effectiveTier, textSizePx, glowBlurPx) {
            if (effectiveTier == LyricsVisualTier.EXPRESSIVE && isCurrentLine) {
                val tokens = layout.placedWords.map { it.displayText }.distinct()
                withContext(Dispatchers.Default) {
                    glowCache.prewarmBatch(
                        words = tokens,
                        textSizePx = textSizePx,
                        typeface = glowTypeface,
                        blurRadiusPx = glowBlurPx
                    )
                }
            }
        }

        val glowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
        val dstRect = remember { RectF() }
        val canvasHeightDp = with(density) { (layout.totalHeightPx + topBreathPadPx + bottomBreathPadPx).toDp() }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(canvasHeightDp)
        ) {
            val nowMs = positionProvider()
            val showInteractiveSweep = isCurrentLine && !isBrowsing
            val baseDim = when {
                isBrowsing -> litColor.copy(alpha = 0.72f)
                isCurrentLine -> litColor.copy(alpha = if (isBackground) 0.34f else 0.40f)
                isPastLine -> dimColor.copy(alpha = dimColor.alpha * 0.85f)
                else -> dimColor
            }
            val effectiveLit = if (isBackground) litColor.copy(alpha = 0.94f) else litColor

            val tintArgb = effectiveLit.toArgb()

            for (pw in layout.placedWords) {
                val wordDurationMs = max(pw.endMs - pw.startMs, 80L)
                val sweep = when {
                    isCurrentLine -> LyricsMotionMath.wordSweepFraction(
                        startMs = pw.startMs,
                        endMs = pw.endMs,
                        nowMs = nowMs,
                        style = wordSweepStyle
                    )
                    isPastLine && !isBrowsing -> 0f
                    else -> 0f
                }

                // Compute lift + scale impulse for active/recently finished syllables.
                val elapsedMs = nowMs - pw.startMs
                val groupElapsedMs = nowMs - pw.groupStartMs
                val groupDurationMs = max(pw.groupEndMs - pw.groupStartMs, 180L)
                val useMotion = showInteractiveSweep && effectiveTier != LyricsVisualTier.LITE && elapsedMs >= 0L
                val liftProgress = if (useMotion && elapsedMs < 950L) {
                    val u = (elapsedMs.toFloat() / 650f).coerceIn(0f, 1f)
                    LyricsMotionMath.sampleEmphasisCached(u)
                } else if (useMotion && nowMs <= pw.endMs) {
                    0.75f
                } else {
                    0f
                }
                val liftY = -liftProgress * maxLiftPx

                val scaleBoost = if (
                    effectiveTier == LyricsVisualTier.EXPRESSIVE &&
                    showInteractiveSweep &&
                    groupElapsedMs in 0L..groupDurationMs + 320L
                ) {
                    val norm = (groupElapsedMs.toFloat() / max(groupDurationMs.toFloat(), 320f)).coerceIn(0f, 1f)
                    val impulse = if (wordSweepStyle == WordSweepStyle.KARAOKE) {
                        LyricsMotionMath.sampleEmphasisCached(norm) * 0.065f
                    } else {
                        LyricsMotionMath.sampleEmphasisCached(norm) * 0.042f
                    }
                    // Fade scale softly back to 1.0 after the word concludes.
                    val tailFade = if (groupElapsedMs > groupDurationMs) {
                        1f - ((groupElapsedMs - groupDurationMs).toFloat() / 320f).coerceIn(0f, 1f)
                    } else 1f
                    1f + impulse * tailFade
                } else {
                    1f
                }

                val drawTop = topBreathPadPx + pw.y + liftY
                val pivotX = pw.groupCenterX
                val pivotY = topBreathPadPx + pw.groupCenterY + liftY

                // Optional EXPRESSIVE blurred glow bloom strictly for active/decaying syllable.
                if (effectiveTier == LyricsVisualTier.EXPRESSIVE && showInteractiveSweep && elapsedMs >= 0L) {
                    val glowAlpha = LyricsMotionMath.emphasisGlowOpacity(elapsedMs, wordDurationMs)
                    if (glowAlpha > 0.02f) {
                        val mask = glowCache.getOrCreateGlowMask(
                            text = pw.displayText,
                            textSizePx = textSizePx,
                            typeface = glowTypeface,
                            blurRadiusPx = glowBlurPx,
                            allowCreate = false
                        )
                        if (mask != null && !mask.bitmap.isRecycled) {
                            withTransform({
                                if (scaleBoost != 1f) {
                                    scale(scaleX = scaleBoost, scaleY = scaleBoost, pivot = Offset(pivotX, pivotY))
                                }
                            }) {
                                drawIntoCanvas { canvas ->
                                    glowPaint.colorFilter = PorterDuffColorFilter(tintArgb, PorterDuff.Mode.SRC_IN)
                                    glowPaint.alpha = (glowAlpha * (if (isBackground) 110f else 155f)).toInt().coerceIn(0, 255)
                                    val w = mask.bitmap.width / mask.scale
                                    val h = mask.bitmap.height / mask.scale
                                    val left = pw.x - mask.padPx
                                    val top = drawTop + pw.baselineOffsetPx - textSizePx * 0.85f - mask.padPx
                                    dstRect.set(left, top, left + w, top + h)
                                    canvas.nativeCanvas.drawBitmap(mask.bitmap, null, dstRect, glowPaint)
                                }
                            }
                        }
                    }
                }

                // Draw text token with constant weight — zero horizontal reflow.
                withTransform({
                    if (scaleBoost != 1f) {
                        scale(scaleX = scaleBoost, scaleY = scaleBoost, pivot = Offset(pivotX, pivotY))
                    }
                }) {
                    val topLeft = Offset(pw.x, drawTop)
                    when {
                        !isCurrentLine || isBrowsing || sweep <= 0.001f -> {
                            drawText(
                                textLayoutResult = pw.layoutResult,
                                color = baseDim,
                                topLeft = topLeft
                            )
                        }
                        effectiveTier == LyricsVisualTier.LITE || sweep >= 0.999f -> {
                            drawText(
                                textLayoutResult = pw.layoutResult,
                                color = effectiveLit,
                                topLeft = topLeft
                            )
                        }
                        wordSweepStyle == WordSweepStyle.KARAOKE -> {
                            drawText(
                                textLayoutResult = pw.layoutResult,
                                color = effectiveLit,
                                topLeft = topLeft
                            )
                        }
                        else -> {
                            val feather = if (wordSweepStyle == WordSweepStyle.SMOOTH) 0.24f else 0.03f
                            val width = pw.widthPx.coerceAtLeast(1f)
                            val lowStop = (sweep - feather).coerceIn(0f, 1f)
                            val highStop = (sweep + feather).coerceIn(lowStop + 0.001f, 1f).coerceAtMost(1f)

                            val heldShimmer = effectiveTier == LyricsVisualTier.EXPRESSIVE && wordDurationMs >= 900L
                            val midHighlight = if (heldShimmer) {
                                Color(
                                    red = (effectiveLit.red * 1.12f).coerceAtMost(1f),
                                    green = (effectiveLit.green * 1.12f).coerceAtMost(1f),
                                    blue = (effectiveLit.blue * 1.12f).coerceAtMost(1f),
                                    alpha = effectiveLit.alpha
                                )
                            } else {
                                effectiveLit
                            }

                            val startX = if (pw.isRtl) pw.x + width else pw.x
                            val endX = if (pw.isRtl) pw.x else pw.x + width

                            val brush = Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0f to effectiveLit,
                                    lowStop to midHighlight,
                                    highStop to baseDim,
                                    1f to baseDim
                                ),
                                startX = startX,
                                endX = endX
                            )
                            drawText(
                                textLayoutResult = pw.layoutResult,
                                brush = brush,
                                topLeft = topLeft
                            )
                        }
                    }
                }
            }
        }
    }
}

@Immutable
private data class WrappedWordLayout(
    val placedWords: List<PlacedWord>,
    val totalHeightPx: Float
)

@Immutable
private data class PlacedWord(
    val displayText: String,
    val layoutResult: TextLayoutResult,
    val x: Float,
    val y: Float,
    val widthPx: Float,
    val heightPx: Float,
    val baselineOffsetPx: Float,
    val startMs: Long,
    val endMs: Long,
    val groupCenterX: Float,
    val groupCenterY: Float,
    val groupStartMs: Long,
    val groupEndMs: Long,
    val isRtl: Boolean
)

private data class MeasuredToken(
    val word: SyncedWord,
    val displayText: String,
    val layoutResult: TextLayoutResult,
    val widthPx: Float,
    val heightPx: Float,
    val baselineOffsetPx: Float,
    val hasTrailingSpace: Boolean,
    val startMs: Long,
    val endMs: Long,
    val isRtl: Boolean
)

private fun buildWrappedWordLayout(
    words: List<SyncedWord>,
    lineStartMs: Long,
    lineEndMs: Long,
    textMeasurer: TextMeasurer,
    textStyle: TextStyle,
    maxWidthPx: Float,
    alignCentered: Boolean,
    alignEnd: Boolean,
    lineHeightFallbackPx: Float
): WrappedWordLayout {
    if (words.isEmpty()) return WrappedWordLayout(emptyList(), lineHeightFallbackPx)

    val spaceAdvancePx = textMeasurer.measure(
        text = AnnotatedString(" "),
        style = textStyle.copy(textAlign = TextAlign.Start),
        maxLines = 1,
        softWrap = false,
        constraints = Constraints(maxWidth = Int.MAX_VALUE)
    ).size.width.toFloat().coerceAtLeast(4f)

    val measureStyle = textStyle.copy(textAlign = TextAlign.Start)

    val measuredTokens = words.mapIndexed { index, rawWord ->
        val rawTrailingSpace = rawWord.word.lastOrNull()?.isWhitespace() == true
        val visible = rawWord.word.trimEnd()
        val display = if (visible.isEmpty()) rawWord.word else visible
        val needsSpace = rawWord.endsWithSpace || rawTrailingSpace || (
            index < words.lastIndex &&
                rawWord.wordGroup < 0 &&
                !isCjkOrPunct(display.lastOrNull()) &&
                !isCjkOrPunct(words[index + 1].word.trimStart().firstOrNull())
            )
        val result = textMeasurer.measure(
            text = AnnotatedString(display),
            style = measureStyle,
            maxLines = 1,
            softWrap = false,
            constraints = Constraints(maxWidth = Int.MAX_VALUE)
        )
        val nextStart = words.getOrNull(index + 1)?.time?.toLong() ?: lineEndMs
        val startMs = rawWord.time.toLong().coerceAtLeast(lineStartMs.coerceAtMost(rawWord.time.toLong()))
        val rawEnd = rawWord.endTime?.toLong()
        val endMs = when {
            rawEnd != null && rawEnd > startMs -> rawEnd
            nextStart > startMs -> nextStart
            else -> max(startMs + 260L, lineEndMs)
        }
        val rtl = runCatching { Bidi(display, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).isRightToLeft }.getOrDefault(false)
        MeasuredToken(
            word = rawWord,
            displayText = display,
            layoutResult = result,
            widthPx = result.size.width.toFloat().coerceAtLeast(1f),
            heightPx = result.size.height.toFloat().coerceAtLeast(lineHeightFallbackPx * 0.85f),
            baselineOffsetPx = result.firstBaseline.takeIf { it > 0f } ?: (result.size.height * 0.8f),
            hasTrailingSpace = needsSpace && index < words.lastIndex,
            startMs = startMs,
            endMs = endMs,
            isRtl = rtl
        )
    }

    // Group consecutive multi-syllable fragments sharing the same non-negative wordGroup
    // so line wrapping keeps whole visual words together.
    val units = mutableListOf<List<MeasuredToken>>()
    var cursor = 0
    while (cursor < measuredTokens.size) {
        val token = measuredTokens[cursor]
        val groupId = token.word.wordGroup
        if (groupId >= 0) {
            val group = mutableListOf(token)
            var next = cursor + 1
            while (next < measuredTokens.size && measuredTokens[next].word.wordGroup == groupId) {
                group.add(measuredTokens[next])
                next++
            }
            units.add(group)
            cursor = next
        } else {
            units.add(listOf(token))
            cursor++
        }
    }

    // Greedy row wrapping respecting unit integrity.
    data class RowEntry(val tokens: List<MeasuredToken>, val widthPx: Float, val heightPx: Float)

    val rows = mutableListOf<RowEntry>()
    var currentRowTokens = mutableListOf<MeasuredToken>()
    var currentRowWidth = 0f
    var currentRowHeight = 0f

    for (unit in units) {
        var unitWidth = 0f
        var unitHeight = 0f
        unit.forEachIndexed { idx, tok ->
            unitWidth += tok.widthPx
            if (tok.hasTrailingSpace && idx < unit.lastIndex) {
                unitWidth += spaceAdvancePx
            }
            unitHeight = max(unitHeight, tok.heightPx)
        }
        val trailingAfterUnit = if (unit.last().hasTrailingSpace) spaceAdvancePx else 0f
        val gapBefore = if (currentRowTokens.isNotEmpty() && currentRowTokens.last().hasTrailingSpace) spaceAdvancePx else 0f

        if (currentRowTokens.isNotEmpty() && currentRowWidth + gapBefore + unitWidth > maxWidthPx) {
            rows.add(RowEntry(currentRowTokens, currentRowWidth, currentRowHeight))
            currentRowTokens = mutableListOf()
            currentRowWidth = 0f
            currentRowHeight = 0f
        }
        if (currentRowTokens.isNotEmpty()) {
            currentRowWidth += gapBefore
        }
        currentRowTokens.addAll(unit)
        currentRowWidth += unitWidth
        currentRowHeight = max(currentRowHeight, unitHeight)
        // Only account for trailing space visually if another token fits on the same row.
        if (trailingAfterUnit > 0f) {
            // Kept via last().hasTrailingSpace check for the next unit.
        }
    }
    if (currentRowTokens.isNotEmpty()) {
        rows.add(RowEntry(currentRowTokens, currentRowWidth, currentRowHeight))
    }

    val rowGapPx = (lineHeightFallbackPx * 0.14f).coerceIn(2f, 12f)
    val placedRaw = mutableListOf<Pair<Int, PlacedWord>>()
    var y = 0f

    for (row in rows) {
        val startX = when {
            alignCentered -> ((maxWidthPx - row.widthPx) / 2f).coerceAtLeast(0f)
            alignEnd -> (maxWidthPx - row.widthPx).coerceAtLeast(0f)
            else -> 0f
        }
        var x = startX
        row.tokens.forEachIndexed { idx, tok ->
            val groupId = tok.word.wordGroup
            val pw = PlacedWord(
                displayText = tok.displayText,
                layoutResult = tok.layoutResult,
                x = x,
                y = y,
                widthPx = tok.widthPx,
                heightPx = tok.heightPx,
                baselineOffsetPx = tok.baselineOffsetPx,
                startMs = tok.startMs,
                endMs = tok.endMs,
                groupCenterX = x + tok.widthPx / 2f,
                groupCenterY = y + tok.heightPx / 2f,
                groupStartMs = tok.startMs,
                groupEndMs = tok.endMs,
                isRtl = tok.isRtl
            )
            placedRaw.add(groupId to pw)
            x += tok.widthPx
            if (tok.hasTrailingSpace && idx < row.tokens.lastIndex) {
                x += spaceAdvancePx
            }
        }
        y += row.heightPx + rowGapPx
    }

    // Backfill shared wordGroup bounds so multi-syllable fragments scale/pulse as one visual word.
    val groupedById = placedRaw.filter { it.first >= 0 }.groupBy({ it.first }, { it.second })
    val finalPlaced = placedRaw.map { (groupId, pw) ->
        if (groupId < 0) return@map pw
        val members = groupedById[groupId] ?: return@map pw
        val minX = members.minOf { it.x }
        val maxX = members.maxOf { it.x + it.widthPx }
        val minY = members.minOf { it.y }
        val maxY = members.maxOf { it.y + it.heightPx }
        val gStart = members.minOf { it.startMs }
        val gEnd = members.maxOf { it.endMs }
        pw.copy(
            groupCenterX = (minX + maxX) / 2f,
            groupCenterY = (minY + maxY) / 2f,
            groupStartMs = gStart,
            groupEndMs = gEnd
        )
    }

    val totalHeight = if (rows.isEmpty()) lineHeightFallbackPx else ceil((y - rowGapPx).coerceAtLeast(lineHeightFallbackPx))
    return WrappedWordLayout(
        placedWords = finalPlaced,
        totalHeightPx = totalHeight
    )
}

private fun isCjkOrPunct(ch: Char?): Boolean {
    if (ch == null) return false
    val block = Character.UnicodeBlock.of(ch)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        block == Character.UnicodeBlock.HIRAGANA ||
        block == Character.UnicodeBlock.KATAKANA ||
        block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
        block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
        block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
}
