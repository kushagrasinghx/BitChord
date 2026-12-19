package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicExternalOn
import androidx.compose.material.icons.rounded.Piano
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.karaoke_device_too_slow
import com.music.bitchord.sharedui.resources.karaoke_failed
import com.music.bitchord.sharedui.resources.karaoke_not_on_output
import com.music.bitchord.sharedui.resources.karaoke_preparing
import com.music.bitchord.sharedui.resources.karaoke_start
import com.music.bitchord.sharedui.resources.karaoke_stem_bass
import com.music.bitchord.sharedui.resources.karaoke_stem_drums
import com.music.bitchord.sharedui.resources.karaoke_stem_other
import com.music.bitchord.sharedui.resources.karaoke_stem_vocals
import com.music.bitchord.sharedui.resources.karaoke_stop
import com.music.bitchord.sharedui.resources.more
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * The lyrics view's buttons, one side at a time. With Karaoke off in Settings it is the
 * layout from before Karaoke: romanization on the left, translation on the right. With it
 * on, the two that change how the words read share the left and the mic has the right.
 */
@Composable
internal fun LyricsToggles(
    translation: LyricsTranslationUi,
    lyrics: List<LyricLine>?,
    karaoke: Boolean,
    left: Boolean,
    enabled: Boolean = true,
    onKaraokeTouch: () -> Unit = {},
    /** What the stem panel frosts over: the lyrics' haze source. */
    hazeState: HazeState? = null,
) {
    val hasLyrics = enabled && !lyrics.isNullOrEmpty()
    val translate = @Composable {
        TranslationToggleButton(
            state = translation.translationState,
            showingTranslation = translation.showingTranslation,
            enabled = hasLyrics,
            onClick = translation.toggleTranslation,
        )
    }
    when {
        left -> Row(verticalAlignment = Alignment.Top) {
            RomanizationToggleButton(
                state = translation.romanizationState,
                showingRomanization = translation.showingRomanization,
                enabled = hasLyrics,
                onClick = translation.toggleRomanization,
            )
            if (karaoke) {
                Spacer(Modifier.width(8.dp))
                translate()
            }
        }
        karaoke -> KaraokeControl(enabled = enabled, onTouch = onKaraokeTouch, hazeState = hazeState)
        else -> translate()
    }
}

/**
 * Karaoke's mic. Tapping it turns Karaoke on and off; while it is on, a column of four
 * discs (vocals, drums, bass, instruments) stands over it on the right, each with its own
 * slider to its left, and tapping a disc mutes that part or brings it back. Offered for
 * every song, timed lyrics or not: the split comes from the audio. What stops it cutting
 * (this output, a song it couldn't read, a phone too slow for it) is said over the column. [onTouch] hears every tap and slide, so the controls around it
 * don't time out while it is being set.
 */
@Composable
internal fun KaraokeControl(enabled: Boolean = true, onTouch: () -> Unit = {}, hazeState: HazeState? = null) {
    val settings = PlayerSettings
    val on by settings.karaokeEnabled.collectAsStateWithLifecycle()
    val status by settings.karaokeStatus.collectAsStateWithLifecycle()
    val unsupported by settings.karaokeUnsupported.collectAsStateWithLifecycle()
    val chrome = LocalPlayerChrome.current
    // Why a tap on a phone too slow for it did nothing, said for a few seconds.
    var explaining by remember { mutableStateOf(false) }
    LaunchedEffect(explaining) {
        if (explaining) {
            delay(EXPLAIN_MS)
            explaining = false
        }
    }

    val preparing = on && status == KaraokeStatus.Preparing
    val discAlpha by animateFloatAsState(if (on) 0.34f else 0.18f, label = "karaokeDisc")
    val tint = when {
        !enabled || unsupported -> chromeWhite(0.42f)
        on && status != KaraokeStatus.Singing && !preparing -> chromeWhite(0.42f)
        on -> Color.White.copy(alpha = if (chrome) CHROME_FULL_ALPHA else 1f)
        else -> chromeWhite(0.78f)
    }
    val description = when {
        !on -> stringResource(Res.string.karaoke_start)
        !stemPanelOpen -> stringResource(Res.string.more)
        preparing -> stringResource(Res.string.karaoke_preparing)
        else -> stringResource(Res.string.karaoke_stop)
    }
    // Put away, the panel comes back for a reason to stop singing, not for every song.
    // Once per reason: this runs again each time the mic returns to the screen.
    LaunchedEffect(on, status) {
        val reason = status.takeIf { on && (it == KaraokeStatus.NotOnThisOutput || it == KaraokeStatus.Failed) }
        if (reason != null && reason != stemPanelReason) stemPanelOpen = true
        stemPanelReason = reason
    }
    // Karaoke on, it opens the panel; with the panel open, it stops Karaoke.
    val tap = {
        onTouch()
        when {
            unsupported -> explaining = true
            on && !stemPanelOpen -> stemPanelOpen = true
            else -> {
                stemPanelOpen = true
                settings.setKaraokeEnabled(!on)
            }
        }
    }
    val note = when {
        unsupported -> stringResource(Res.string.karaoke_device_too_slow).takeIf { explaining }
        !on -> null
        status == KaraokeStatus.NotOnThisOutput -> stringResource(Res.string.karaoke_not_on_output)
        status == KaraokeStatus.Failed -> stringResource(Res.string.karaoke_failed)
        preparing -> stringResource(Res.string.karaoke_preparing)
        else -> null
    }
    Box(
        modifier = Modifier
            .size(DISC)
            .clip(CircleShape)
            .additiveChrome(chrome)
            .background(Color.White.copy(alpha = discAlpha))
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = tap,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (preparing) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = tint, strokeWidth = 1.7.dp)
        } else {
            Icon(Icons.Rounded.MicExternalOn, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        }
        // In a popup rather than laid out: the column stands over the lyrics, outside the
        // mic's own slot, and has to take touches there.
        val outsetPx = with(LocalDensity.current) { PANEL_END_PADDING.roundToPx() }
        val shown = remember { MutableTransitionState(false) }
        shown.targetState = enabled && (if (on) stemPanelOpen else note != null)
        if (shown.currentState || shown.targetState) {
            Popup(
                popupPositionProvider = remember(outsetPx) { OverAnchor(outsetPx) },
                // A tap off the panel, or Back, puts it away and leaves Karaoke playing.
                onDismissRequest = { if (on) stemPanelOpen = false },
                // Held like a menu while it is the mixer, so the tap that puts it away
                // doesn't also land on a line of the lyrics. A passing note holds nothing.
                properties = PopupProperties(focusable = on && shown.targetState, clippingEnabled = false),
            ) {
                Column(horizontalAlignment = Alignment.End) {
                    AnimatedVisibility(visibleState = shown, enter = fadeIn(), exit = fadeOut()) {
                        StemColumn(stems = on && !unsupported, note = note, onTouch = onTouch, hazeState = hazeState)
                    }
                    Spacer(Modifier.height(PANEL_GAP))
                    // Undrawn, over the mic: the mic shows through, and while the panel
                    // holds the taps this is how the mic is still pressed.
                    Box(
                        Modifier
                            .padding(end = PANEL_END_PADDING)
                            .size(DISC)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = tap,
                            )
                            .semantics { contentDescription = description },
                    )
                }
            }
        }
    }
}

/**
 * The four discs with their sliders, and any note, on the panel the share-lyrics bar is
 * drawn on. Bare, the bars lay straight across the words, a full one read as a line
 * struck through them, and nothing said which bar was which.
 */
@Composable
private fun StemColumn(stems: Boolean, note: String?, onTouch: () -> Unit, hazeState: HazeState?) {
    val settings = PlayerSettings
    val saved by settings.karaokeMix.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .playerBarSurface(PanelShape, hazeState)
            .padding(start = 16.dp, end = PANEL_END_PADDING, top = 10.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.End,
    ) {
        if (note != null) {
            Text(
                note,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = SLIDER + 12.dp + DISC).padding(vertical = 4.dp),
            )
        }
        if (stems) {
            for (stem in KaraokeStem.entries) {
                StemRow(stem, saved[stem]) {
                    onTouch()
                    settings.setKaraokeLevel(stem, it)
                }
            }
        }
    }
}

@Composable
private fun StemRow(stem: KaraokeStem, saved: Float, onChange: (Float) -> Unit) {
    var level by remember { mutableFloatStateOf(saved) }
    LaunchedEffect(saved) { level = saved }
    // A muted part's disc brings back the level it had, not full volume.
    var beforeMute by remember { mutableFloatStateOf(1f) }
    val label = stringResource(stem.label)
    val set = { value: Float ->
        level = value.coerceIn(0f, 1f)
        onChange(level)
    }
    val muted = level <= 0.001f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(SLIDER)) {
            Text(
                label,
                color = Color.White.copy(alpha = if (muted) 0.45f else 0.78f),
                fontSize = 12.sp,
                lineHeight = 14.sp,
                maxLines = 1,
            )
            ThinSlider(
                value = level,
                onValueChange = set,
                idleHeight = 6.dp,
                activeHeight = 10.dp,
                modifier = Modifier.semantics {
                    contentDescription = label
                    stateDescription = "${(level * 100).roundToInt()}%"
                    progressBarRangeInfo = ProgressBarRangeInfo(level, 0f..1f)
                    setProgress { set(it); true }
                },
            )
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .size(DISC)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (muted) 0.12f else 0.26f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        if (muted) {
                            set(beforeMute.takeIf { it > 0.001f } ?: 1f)
                        } else {
                            beforeMute = level
                            set(0f)
                        }
                    },
                )
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                stem.icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (muted) 0.45f else 1f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

private val KaraokeStem.label: StringResource
    get() = when (this) {
        KaraokeStem.Vocals -> Res.string.karaoke_stem_vocals
        KaraokeStem.Drums -> Res.string.karaoke_stem_drums
        KaraokeStem.Bass -> Res.string.karaoke_stem_bass
        KaraokeStem.Other -> Res.string.karaoke_stem_other
    }

private val KaraokeStem.icon: ImageVector
    get() = when (this) {
        KaraokeStem.Vocals -> Icons.Rounded.Mic
        KaraokeStem.Drums -> DrumIcon
        KaraokeStem.Bass -> BassIcon
        KaraokeStem.Other -> Icons.Rounded.Piano
    }

/** A snare drum with two sticks over it, drawn in line: Material has no drum. */
private val DrumIcon: ImageVector by lazy {
    lineIcon("KaraokeDrum") {
        // Sticks.
        moveTo(6f, 3f); lineTo(10.5f, 8.2f)
        moveTo(18f, 3f); lineTo(13.5f, 8.2f)
        // Top skin.
        moveTo(4f, 11f)
        arcTo(8f, 2.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 20f, 11f)
        arcTo(8f, 2.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4f, 11f)
        // Shell and its lower rim.
        moveTo(4f, 11f); lineTo(4f, 17f)
        arcTo(8f, 2.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 20f, 17f)
        lineTo(20f, 11f)
    }
}

/**
 * An electric bass: a small double-bump body with its two pickups cut out, a long neck and
 * a headstock with all four pegs on one side. Material has no instrument but the piano.
 */
private val BassIcon: ImageVector by lazy {
    ImageVector.Builder("KaraokeBass", 24.dp, 24.dp, 24f, 24f)
        .path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
            // The body: the outline of two overlapping bouts.
            moveTo(11.29f, 16.69f)
            arcTo(4.1f, 4.1f, 0f, isMoreThanHalf = true, isPositiveArc = true, 7.51f, 12.91f)
            arcTo(2.8f, 2.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 11.29f, 16.69f)
            close()
            // The pickups, across the strings.
            moveTo(6.48f, 14.89f); lineTo(9.31f, 17.72f); lineTo(9.90f, 17.13f); lineTo(7.07f, 14.30f); close()
            moveTo(4.85f, 16.24f); lineTo(7.96f, 19.35f); lineTo(8.56f, 18.75f); lineTo(5.45f, 15.64f); close()
        }
        .path(stroke = SolidColor(Color.White), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
            moveTo(10f, 14.2f); lineTo(19f, 5.2f)
        }
        .path(stroke = SolidColor(Color.White), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round) {
            moveTo(18.9f, 5.3f); lineTo(21.3f, 2.9f)
        }
        .path(fill = SolidColor(Color.White)) {
            circle(20.24f, 6.44f, 0.5f)
            circle(20.86f, 5.82f, 0.5f)
            circle(21.48f, 5.2f, 0.5f)
            circle(22.1f, 4.58f, 0.5f)
        }
        .build()
}

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx + r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx - r, cy)
    close()
}

private fun lineIcon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
        stroke = SolidColor(Color.White),
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = draw,
    ).build()

/**
 * The popup's foot on the mic, so its undrawn disc lies over the mic and the panel stands
 * above it, discs in line: the panel's own end padding, [outset], hangs past the mic's edge.
 */
private class OverAnchor(private val outset: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.right + outset - popupContentSize.width)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        return IntOffset(x, (anchorBounds.bottom - popupContentSize.height).coerceAtLeast(0))
    }
}

/**
 * Whether the stem panel is out while Karaoke plays. Kept here rather than in the mic,
 * which leaves composition each time the lyrics' controls hide: a panel put away stays
 * away when they come back.
 */
private var stemPanelOpen by mutableStateOf(true)

/** The reason to stop singing that last brought the panel back; kept here for the same reason. */
private var stemPanelReason: KaraokeStatus? = null

private val DISC = 34.dp
private val SLIDER = 132.dp
private val PANEL_END_PADDING = 10.dp
private val PANEL_GAP = 10.dp
private val PanelShape = RoundedCornerShape(22.dp)
private const val EXPLAIN_MS = 4_000L
