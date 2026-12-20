package com.music.bitchord.ui.player

import dev.chrisbanes.haze.HazeState
import com.music.bitchord.sharedui.resources.*

import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.components.ExplicitBadge
import com.music.bitchord.ui.components.menuAnchor
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.theme.stableStatusBarInsets
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song

/**
 * The widest the two columns are allowed to get between them, centred in
 * whatever is left over.
 *
 * Without a cap the lyric column simply takes every pixel past the artwork,
 * and on a wide window that is a column of text with a hand's width of empty
 * backdrop trailing off the right of every line. Lyrics are read down, not
 * across: past a certain measure the extra width is further for the eye to
 * travel back rather than more room for the words.
 */
private val LANDSCAPE_PLAYER_MAX_WIDTH = 1100.dp

/**
 * The cap on a desktop-class window (see [LANDSCAPE_LARGE_HEIGHT]): wide
 * enough that the columns, not the cap, decide their width.
 */
private val LANDSCAPE_PLAYER_MAX_WIDTH_LARGE = 1600.dp

/**
 * At or above this height the window is a desktop, not a phone on its side:
 * the player takes desktop proportions — wider columns, a bigger sleeve (or a
 * wide 16:9 video panel), larger credits and transport.
 */
private val LANDSCAPE_LARGE_HEIGHT = 700.dp

/**
 * Below this height the landscape player tightens its right column — smaller
 * transport, shorter gaps — so a phone on its side fits the credits, the
 * scrubber, the transport and the volume bar between its status and
 * navigation bars without any of them falling off the bottom.
 */
private val LANDSCAPE_COMPACT_HEIGHT = 440.dp

/**
 * Side margin of the landscape player's sleeve column and credits on a
 * phone-height window, in place of [PLAYER_GUTTER].
 */
private val LANDSCAPE_GUTTER_COMPACT = 20.dp

/**
 * How the right column hands over between the player, the lyrics and the
 * queue. The left column never moves, so a crossfade is the whole transition —
 * the same page being turned, not a panel being opened.
 */
private const val LANDSCAPE_PANE_FADE_IN_MS = 220
private const val LANDSCAPE_PANE_FADE_IN_DELAY_MS = 90
private const val LANDSCAPE_PANE_FADE_OUT_MS = 140

/** Saturates the content away: reCover's grayscale artwork backdrop. A
 *  saveLayer with a saturation-0 paint — portable to skiko's software
 *  rasteriser, unlike blend-mode or RenderEffect tricks. */
private val GRAYSCALE_MATRIX = androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }

private fun Modifier.grayscale(): Modifier = drawWithContent {
    val paint = androidx.compose.ui.graphics.Paint().apply {
        colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(GRAYSCALE_MATRIX)
    }
    drawIntoCanvas { canvas ->
        canvas.saveLayer(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset.Zero, size), paint)
        drawContent()
        canvas.restore()
    }
}

/** Which of its three things the player's content column is showing. */
internal enum class PlayerPane { Main, Lyrics, Queue }

/** The landscape sleeve's corner radius, at rest. */
internal val LANDSCAPE_ART_CORNER = 22.dp

/** The landscape sleeve's shape at rest, for a caller with no docking to do. */
private val LandscapeArtShape = RoundedCornerShape(LANDSCAPE_ART_CORNER)

/** Room above the landscape columns for the sheet's drag handle. */
private val LANDSCAPE_HANDLE_STRIP = 24.dp

/**
 * The player in a landscape window — a tablet, or a phone on its side. See
 * [landscapePlayerAvailable].
 *
 * Two columns of equal width. The left one is the same in every state: the
 * sleeve, and under it the lyrics / output / queue row with the output name —
 * the controls for *which* of the three the right column shows. The right one
 * is that one thing: the credits and transport, the lyric sheet or the queue.
 * Nothing else is drawn twice and nothing moves between columns, so opening
 * the lyrics or the queue is only ever the right column's page being turned.
 *
 * Purely the arrangement. Every slot is built by [NowPlayingScreen], which is
 * where the state behind all of them lives — the same state the portrait
 * player reads, so rotating mid-song carries the open panel, the scrub and the
 * translation mode straight across.
 *
 * Held to [LANDSCAPE_PLAYER_MAX_WIDTH] and centred, inside the safe-drawing
 * insets: a phone on its side has its status bar, navigation bar and camera
 * cutout down the short edges, and the player's content keeps clear of all
 * three while its backdrop still runs underneath them.
 */
@Composable
internal fun LandscapePlayerLayout(
    pane: PlayerPane,
    background: @Composable (Modifier) -> Unit,
    /** Full-bleed artwork for a lyrics theme that takes over the backdrop
     *  (reCover): drawn over [background], under the scrim. Never called
     *  unless [LyricsArtStyle.FULL_BLEED_FADE] is in force. */
    fullBleedBackdrop: @Composable (Modifier) -> Unit = {},
    /** The full-bleed theme's corner song card (reCover); shown only then. */
    infoChip: @Composable () -> Unit = {},
    /** The sleeve; handed a modifier that already fixes its square size. */
    artwork: @Composable (Modifier) -> Unit,
    /** The row under the sleeve, emitted into its column. */
    actions: @Composable () -> Unit,
    /** Credits and transport. [compact] is a phone-height window, [large] a desktop one. */
    mainPane: @Composable (compact: Boolean, large: Boolean) -> Unit,
    lyricsPane: @Composable () -> Unit,
    queuePane: @Composable () -> Unit,
    /** The sleeve slot holds a music video: it takes the video's 16:9 shape
     *  instead of the sleeve's square, as wide as the column allows. */
    videoActive: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        background(Modifier.fillMaxSize())
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                // The status bar counted whether or not it is showing, so the
                // layout holds still when the player hides it.
                .windowInsetsPadding(WindowInsets.safeDrawing.union(stableStatusBarInsets())),
            contentAlignment = Alignment.TopCenter,
        ) {
            val compact = maxHeight < LANDSCAPE_COMPACT_HEIGHT
            val large = maxHeight >= LANDSCAPE_LARGE_HEIGHT
            val gutter = if (compact) LANDSCAPE_GUTTER_COMPACT else PLAYER_GUTTER
            // Desktop only (see [desktopStackedPlayerPanes]): a desktop window
            // gives the video the wider share and the glass treatment, but the
            // panes switch one at a time exactly as they do on a tablet —
            // lyrics stay hidden until the toggle asks for the sheet.
            val stackedPanes = large && desktopStackedPlayerPanes
            // A picked lyrics theme can take over the artwork: reCover fills
            // the player edge to edge with the blurred sleeve and hides the
            // separate pane. DEFAULT (and Android) draw exactly what they
            // always did.
            val lyricsTheme = LocalLyricsTheme.current
            val fullBleedArt = stackedPanes && pane == PlayerPane.Lyrics &&
                lyricsTheme.artStyle == LyricsArtStyle.FULL_BLEED_FADE

            if (fullBleedArt) {
                // reCover: the sleeve fills the player edge to edge, blurred,
                // and fades toward the lyrics so the words stay readable.
                // The sleeve draws square: size it to the LONGER axis and
                // centre it, so it covers rather than letterboxes. Scaled a
                // touch past the edges so the blur has no dark rim.
                val coverSize = maxOf(maxWidth, maxHeight)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    fullBleedBackdrop(
                        Modifier
                            .size(coverSize)
                            .graphicsLayer { scaleX = 1.12f; scaleY = 1.12f }
                            // reCover's art is sharp, not blurred: the
                            // grayscale is the treatment. wavr.noFx skips it
                            // for capture runs whose rasteriser can't draw it.
                            .then(
                                if (lyricsTheme.grayscaleArt &&
                                    System.getProperty("wavr.noFx") != "true"
                                ) {
                                    Modifier.grayscale()
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
                // reCover barely darkens: the art stays bright on the left and
                // the gradient only deepens where the words run.
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to Color(0x00000000),
                                0.35f to Color(0x59000000),
                                0.55f to Color(0xB3000000),
                                1.0f to Color(0xF2000000),
                            ),
                        ),
                )
                if (lyricsTheme.infoChip) {
                    // reCover's corner card: top-left, over the artwork.
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(20.dp),
                    ) {
                        infoChip()
                    }
                }
            }

            Row(
                modifier = Modifier
                    .widthIn(max = if (large) LANDSCAPE_PLAYER_MAX_WIDTH_LARGE else LANDSCAPE_PLAYER_MAX_WIDTH)
                    .fillMaxSize()
                    .padding(
                        top = LANDSCAPE_HANDLE_STRIP + if (compact) 0.dp else if (large) 10.dp else 22.dp,
                        bottom = if (compact) 8.dp else if (large) 14.dp else 20.dp,
                    ),
            ) {
                Column(
                    modifier = Modifier
                        // A desktop music video takes the wider share: the
                        // 16:9 picture reads bigger, the stacked column
                        // beside it loses nothing it needs.
                        .weight(if (stackedPanes && videoActive) 1.22f else 1f)
                        .fillMaxHeight()
                        .padding(horizontal = gutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // The sleeve is square and takes whichever of the two axes
                    // runs out first once the row below has had its height —
                    // the column's width on a big tablet, the height on
                    // anything shorter. Measured here rather than estimated,
                    // so the row under it can never be pushed off the bottom.
                    // A full-bleed theme hides the sleeve: the artwork is
                    // already the whole backdrop. The row under it keeps its
                    // place at the bottom of the column.
                    if (fullBleedArt) {
                        Spacer(Modifier.weight(1f))
                    } else {
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Desktop glass: a hairline rim catches the panel's
                        // edge against the artwork wash behind it.
                        val rimColor = chromeWhite(0.36f)
                        if (videoActive) {
                            // The video's own shape, not the sleeve's square:
                            // 16:9, as wide as the column allows, height-capped
                            // so the row under it keeps its room.
                            val fitHeight = maxWidth * 9 / 16
                            artwork(
                                (if (fitHeight <= maxHeight) {
                                    Modifier.fillMaxWidth().height(fitHeight)
                                } else {
                                    Modifier.height(maxHeight).width(maxHeight * 16 / 9)
                                }).then(
                                    if (stackedPanes) {
                                        Modifier.border(
                                            0.5.dp,
                                            rimColor,
                                            RoundedCornerShape(LANDSCAPE_ART_CORNER),
                                        )
                                    } else {
                                        Modifier
                                    },
                                ),
                            )
                        } else {
                            val artSize = minOf(maxWidth, maxHeight)
                            if (lyricsTheme.artStyle == LyricsArtStyle.CIRCLE_SPIN) {
                                // Spinning Record: the sleeve is the label of
                                // a vinyl disc — black record behind, round
                                // cover turning slowly in the middle.
                                val spinAngle by rememberInfiniteTransition()
                                    .animateFloat(
                                        initialValue = 0f,
                                        targetValue = 360f,
                                        animationSpec = infiniteRepeatable(
                                            tween(14000, easing = LinearEasing),
                                        ),
                                    )
                                Box(
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier
                                            .size(artSize)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(Color(0xFF141414))
                                            .border(
                                                0.5.dp,
                                                rimColor,
                                                androidx.compose.foundation.shape.CircleShape,
                                            ),
                                    )
                                    artwork(
                                        Modifier
                                            .size(artSize * 0.64f)
                                            .graphicsLayer { rotationZ = spinAngle }
                                            .clip(androidx.compose.foundation.shape.CircleShape),
                                    )
                                    Box(
                                        Modifier
                                            .size(14.dp)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(Color(0xFF0A0A0A))
                                            .border(
                                                1.dp,
                                                rimColor,
                                                androidx.compose.foundation.shape.CircleShape,
                                            ),
                                    )
                                }
                            } else {
                            artwork(
                                Modifier
                                    .size(artSize)
                                    .then(
                                        if (stackedPanes) {
                                            Modifier.border(
                                                0.5.dp,
                                                rimColor,
                                                RoundedCornerShape(LANDSCAPE_ART_CORNER),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                            }
                        }
                    }
                    }
                    Spacer(Modifier.height(if (compact) 12.dp else 24.dp))
                    actions()
                }

                val layoutPane = pane
                AnimatedContent(
                    targetState = layoutPane,
                    transitionSpec = {
                        fadeIn(
                            tween(
                                LANDSCAPE_PANE_FADE_IN_MS,
                                delayMillis = LANDSCAPE_PANE_FADE_IN_DELAY_MS,
                            ),
                        ) togetherWith fadeOut(tween(LANDSCAPE_PANE_FADE_OUT_MS))
                    },
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    label = "landscapePane",
                ) { shown ->
                    when {
                        shown == PlayerPane.Lyrics && stackedPanes -> Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = gutter)
                                // A full-bleed theme drops the frosted card:
                                // its lyrics sit straight on the artwork.
                                .then(
                                    if (fullBleedArt) {
                                        Modifier
                                    } else {
                                        // A flat-colour theme (Material 3's
                                        // warm brown) swaps the frost for its
                                        // own solid sheet.
                                        val solidCard = (lyricsTheme.background as?
                                            LyricsBackground.Solid)?.color
                                        Modifier
                                            // Desktop glass: the lyric sheet sits on a frosted
                                            // card over the artwork wash, the way the phone's
                                            // sheets frost what's under them.
                                            .clip(RoundedCornerShape(LANDSCAPE_ART_CORNER))
                                            .background(
                                                solidCard?.copy(alpha = 0.94f)
                                                    ?: chromeWhite(0.26f),
                                            )
                                            .border(
                                                0.5.dp,
                                                chromeWhite(0.34f),
                                                RoundedCornerShape(LANDSCAPE_ART_CORNER),
                                            )
                                    },
                                )
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                        ) {
                            lyricsPane()
                        }
                        shown == PlayerPane.Main -> Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = gutter),
                            contentAlignment = Alignment.Center,
                        ) {
                            mainPane(compact, large)
                        }
                        // The lyric sheet and the queue both reach back across
                        // [PLAYER_GUTTER] on their own (see
                        // [bleedHorizontally]), so that is the padding they
                        // get: their scroll areas then run exactly to the
                        // column's edges.
                        shown == PlayerPane.Lyrics -> Box(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = PLAYER_GUTTER),
                        ) {
                            lyricsPane()
                        }
                        else -> Box(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = PLAYER_GUTTER),
                        ) {
                            queuePane()
                        }
                    }
                }
            }

            // The sheet closes from a downward drag anywhere nothing else
            // claims, as it does in portrait; this is only the promise.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = 8.dp)
                    .width(38.dp)
                    .height(5.dp)
                    .shadow(2.dp, RoundedCornerShape(3.dp), clip = false)
                    .clip(RoundedCornerShape(3.dp))
                    .additiveChrome(LocalPlayerChrome.current)
                    .background(chromeWhite(0.70f)),
            )
        }
    }
}

/**
 * The landscape player's sleeve: the still cover, and over it the looping
 * clip when there is one.
 *
 * Draws from the screen's own [request][PlayerArtwork.request] rather than a
 * request of its own, so it shares the portrait sleeve's bitmap, its retries
 * and its [loaded][PlayerArtwork.loaded] — rotating never reloads the cover.
 *
 * The clip keeps playing whichever pane is up. The portrait player stops it
 * because its sleeve shrinks to a thumbnail behind a panel; this one never
 * shrinks.
 */
@Composable
internal fun LandscapeArtwork(
    art: PlayerArtwork,
    autoMixFrames: AutoMixCoverFrames?,
    artLoaded: Boolean,
    canvas: CanvasArtwork?,
    canvasPair: AutoMixCanvasTracks?,
    canvasRendered: Boolean,
    isPlaying: Boolean,
    onCanvasRenderedChange: (Boolean) -> Unit,
    hideCanvas: Boolean,
    /** A hidden clip's opacity: zero, or an outgoing Spotify Canvas fading out before an AutoMix reveal. */
    hiddenCanvasAlpha: () -> Float = { 0f },
    /** Hold the outgoing clip on its frame for the AutoMix reveal. */
    freezeCanvas: Boolean = false,
    transitionAlpha: () -> Float,
    transitionStill: () -> ImageBitmap?,
    transitionStillVisible: () -> Boolean,
    captureStill: Boolean,
    onStillCaptured: (ImageBitmap?, Long) -> Unit,
    onClipResumed: () -> Unit,
    modifier: Modifier = Modifier,
    /** Halts the clip for a transition — see [CanvasArtworkPlayer]'s own. */
    pausedForTransition: Boolean = false,
    /**
     * The sleeve's shape, asked for each frame: its corner rounds off into the
     * mini player's cover's as the player docks into it.
     */
    sleeveShape: () -> Shape = { LandscapeArtShape },
    /** How much of the sleeve's shadow is cast, 1 at rest. */
    shadowFraction: () -> Float = { 1f },
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val casts = artLoaded || canvasRendered
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // What `.shadow` and then `.clip` laid down, asked for in the
                // layers' own blocks so a docking player can move them
                // without recomposing the sleeve.
                //
                // Only cast once there is a picture: on the flat placeholder
                // tile a shadow reads as a second, darker square.
                .graphicsLayer {
                    shadowElevation = if (casts) 22.dp.toPx() * shadowFraction() else 0f
                    shape = sleeveShape()
                    // As `.shadow` did: it clips only when it casts.
                    clip = casts
                }
                .graphicsLayer {
                    shape = sleeveShape()
                    clip = true
                }
                .background(Color.Black.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            if (!artLoaded && !canvasRendered) {
                Icon(
                    imageVector = BitChordIcons.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxSize(0.36f),
                )
            }
            AutoMixPlayerCover(
                art = art,
                frames = autoMixFrames.baseUnderCanvas(canvasPair),
                // Not drawn under a clip that got there first — see the
                // portrait sleeve's note on TextureView stacking order.
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (artLoaded || !canvasRendered) drawContent()
                        if (!hideCanvas && canvas?.source == CanvasSource.APPLE && transitionStillVisible()) {
                            transitionStill()?.let { drawCropped(it, if (artLoaded) transitionAlpha() else 1f) }
                        }
                    },
            )
            CanvasPresentationHost(canvas, canvasPair?.incomingClip) { clip, standby ->
                CanvasArtworkPlayer(
                    canvas = clip,
                    isPlaying = isPlaying,
                    pausedForTransition = pausedForTransition || (standby && canvasPair?.started != true) ||
                        (!standby && freezeCanvas),
                    presentationAlpha = {
                        if (standby) 1f
                        else if (hideCanvas) hiddenCanvasAlpha()
                        else if (clip.source != CanvasSource.APPLE) 1f
                        else if (transitionStillVisible()) 0f
                        else if (artLoaded) transitionAlpha() else 1f
                    },
                    captureStill = !standby && !hideCanvas && clip.source == CanvasSource.APPLE && captureStill,
                    onStillCaptured = { image, position ->
                        if (!standby && clip.source == CanvasSource.APPLE) onStillCaptured(image, position)
                    },
                    onResumed = { if (!standby && clip.source == CanvasSource.APPLE) onClipResumed() },
                    onRenderedChanged = {
                        if (standby) canvasPair?.reportIncoming(it) else {
                            onCanvasRenderedChange(it)
                            canvasPair?.reportOutgoing(it)
                        }
                    },
                    revealInstantly = standby,
                    nowPlaying = true,
                    organicReveal = if (standby) canvasPair?.standbyReveal(!pausedForTransition) else null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            val incoming = autoMixFrames?.incoming
            if (incoming != null && canvasPair?.liveOutgoing == true && !canvasPair.liveIncoming) {
                AutoMixIncomingStill(incoming, canvasPair::reveal, canvasPair.generation)
            }
        }
        overlay()
    }
}

/**
 * The landscape player's right column in its main state: where the session
 * came from, the credits, the current line, the scrubber, the transport and
 * the volume bar — the portrait half-player, less the row the left column
 * already has.
 *
 * Centred in the column rather than pinned to its foot: there is no artwork
 * above it here to hand the spare height to.
 */
@Composable
internal fun LandscapeMainPane(
    compact: Boolean,
    /** Desktop-class window: the column runs wider than a phone's measure. */
    large: Boolean = false,
    /** "Playing from …", or null where Settings hides it. */
    caption: String?,
    onOpenCaption: () -> Unit,
    credits: @Composable () -> Unit,
    /** The one-line lyric over the scrubber; null where synced lyrics are off. */
    lyricStrip: (@Composable () -> Unit)?,
    scrubber: @Composable () -> Unit,
    transport: @Composable () -> Unit,
    /** Null where Settings hides the volume bar. */
    volume: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(max = if (large) 780.dp else PLAYER_MAX_WIDTH)
            .fillMaxWidth(),
    ) {
        if (caption != null) {
            PlaybackOriginCaption(
                text = caption,
                onClick = onOpenCaption,
                textAlign = TextAlign.Start,
                contentPadding = PaddingValues(vertical = 2.dp),
            )
            Spacer(Modifier.height(if (compact) 4.dp else 14.dp))
        }
        credits()
        Spacer(Modifier.height(if (compact) 2.dp else 18.dp))
        lyricStrip?.invoke()
        if (lyricStrip != null) {
            Spacer(Modifier.height(if (compact) 2.dp else 10.dp))
        }
        scrubber()
        Spacer(Modifier.height(if (compact) 0.dp else 22.dp))
        transport()
        if (volume != null) {
            Spacer(Modifier.height(if (compact) 0.dp else 20.dp))
            volume()
        }
    }
}

/**
 * Title, artist, like and the three-dot menu, for the landscape player.
 *
 * Marquee rather than a plain ellipsis, matching the portrait player: a tablet
 * is wider, not infinitely wide, and a long title truncated on the one surface
 * with room to scroll it would be the odd one out.
 */
@Composable
internal fun LandscapeCredits(
    song: Song,
    infoTransition: SongInfoTransition,
    signedIn: Boolean,
    likeStatus: LikeStatus,
    /** The menu glyph is briefly the undo arrow after a quality upgrade. */
    showRevertCue: Boolean,
    onToggleLike: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    /** Null browse id for anyone but the lead credit — see [NowPlayingScreen]. */
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
    /** Blurred behind the star and ⋯ — see [GlassDiscPair]. */
    hazeState: HazeState? = null,
    overlayOpen: () -> Boolean = { false },
    /** Desktop-class window: the credits step up a size. */
    large: Boolean = false,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        SlidingSongInfo(
            song = song,
            transition = infoTransition,
            modifier = Modifier.weight(1f).additiveChrome(LocalPlayerChrome.current),
        ) { infoSong ->
            val song = infoSong
            Column {
                var titleOverflowing by remember { mutableStateOf(false) }
                val artistColor = chromeWhite(0.55f)
                MarqueeText(
                    text = song.title,
                    style = if (large) {
                        MaterialTheme.typography.headlineMedium
                    } else {
                        MaterialTheme.typography.headlineSmall
                    },
                    color = Color.White,
                    onOverflowChange = { titleOverflowing = it },
                    // Before the title, in the artist line's colour.
                    leading = if (song.isExplicit == true) {
                        { ExplicitBadge(artistColor) }
                    } else {
                        null
                    },
                    modifier = Modifier.opensPage(song.albumId, onOpenAlbum),
                )
                Spacer(Modifier.height(4.dp))
                ArtistCreditsMarquee(
                    text = song.artist,
                    credits = remember(song.artist, song.artists, song.artistId) {
                        artistCredits(song.artist, song.artists, song.artistId)
                    },
                    style = (if (large) {
                        MaterialTheme.typography.titleLarge
                    } else {
                        MaterialTheme.typography.titleMedium
                    }).copy(fontWeight = FontWeight.W500),
                    color = artistColor,
                    // A title that's also scrolling gets to go first — starting
                    // together reads as clutter, so the artist waits a beat.
                    startDelayMillis = if (titleOverflowing) MARQUEE_ARTIST_STAGGER_MS else 0L,
                    onOpenArtist = onOpenArtist,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        // Same gate as the portrait player's: no account to like against for a
        // guest — but a local file or a finished download is liked on the
        // device, which needs none.
        GlassDiscPair(hazeState = hazeState, overlayOpen = overlayOpen) {
            if (signedIn || song.localUri != null) {
                val liked = likeStatus == LikeStatus.LIKE
                CircleGlyph(
                    icon = if (liked) BitChordIcons.StarFilled else BitChordIcons.Star,
                    contentDescription = stringResource(
                        if (liked) Res.string.remove_from_liked else Res.string.like,
                    ),
                    onClick = onToggleLike,
                    active = liked,
                    haptic = if (liked) Haptic.ToggleOff else Haptic.ToggleOn,
                )
                Spacer(Modifier.width(8.dp))
            }
            CircleGlyph(
                icon = if (showRevertCue) Icons.AutoMirrored.Rounded.Undo else Icons.Rounded.MoreHoriz,
                contentDescription = stringResource(Res.string.more),
                onClick = onOpenMenu,
                modifier = Modifier.menuAnchor(),
            )
        }
    }
}

/**
 * The landscape player's right column with the lyrics open: the sheet, and
 * under it the romanize / source / translate bar.
 *
 * The bar is where the portrait player's status line and its two floating
 * toggles went. There the line sits over the scrubber and the toggles float
 * over the foot of the words; here there is no scrubber beside the lyrics, and
 * the bar gives all three a place of their own that costs the sheet no lines.
 */
@Composable
internal fun LandscapeLyricsPane(
    hasLyrics: Boolean,
    /** Shown in place of the sheet while there are no lines to draw. */
    placeholder: String,
    status: String,
    onStatusClick: () -> Unit,
    /** Whether lines are being picked, which is what the bar stands in for. */
    picking: Boolean = false,
    /** The pick bar itself, drawn in place of the row below. */
    pickBar: @Composable () -> Unit = {},
    romanizationToggle: @Composable () -> Unit,
    translationToggle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    panel: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        // The status bar under the sheet fades away a couple of seconds after
        // the last touch, so the words sit on their own; any tap on the pane
        // (a line seek included) brings it back for another moment.
        var barNonce by remember { mutableIntStateOf(0) }
        var barVisible by remember { mutableStateOf(true) }
        LaunchedEffect(status) { barNonce++ }
        LaunchedEffect(barNonce) {
            barVisible = true
            delay(2_000)
            barVisible = false
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(pass = PointerEventPass.Initial, requireUnconsumed = false)
                        barNonce++
                    }
                },
        ) {
            if (hasLyrics) {
                panel(Modifier.fillMaxSize())
            } else {
                // Held at a fixed line rather than through
                // [LyricsUnavailableLine] or [LyricsLoadingLine]: those fade
                // out after a few seconds, which here would leave the whole
                // column blank for as long as the track keeps playing.
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        // While a pick is open the row below gives way to the bar: the two
        // toggles in it would redraw the very lines the pick is indexing, and
        // the status line is the one thing the bar's own Cancel and Share sit
        // where.
        if (picking) {
            Box(Modifier.fillMaxWidth()) { pickBar() }
        } else {
        AnimatedVisibility(
            visible = barVisible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(450)),
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Fixed slots either side whether or not the toggles are drawn, so
            // the status line stays centred as lyrics arrive.
            Box(Modifier.size(34.dp)) { if (hasLyrics) romanizationToggle() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                LyricsStatusWithChange(
                    status = status,
                    onStatusClick = onStatusClick,
                )
            }
            Box(Modifier.size(34.dp)) { if (hasLyrics) translationToggle() }
        }
        }
        }
    }
}
