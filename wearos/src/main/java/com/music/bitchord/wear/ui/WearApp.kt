package com.music.bitchord.wear.ui

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.music.bitchord.wear.R
import com.music.bitchord.wear.WearProtocol as P
import com.music.bitchord.wear.data.Link
import com.music.bitchord.wear.data.PhoneLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PLAYER = "player"
private const val QUEUE = "queue"
private const val MORE = "more"
private const val OUTPUT = "output"
private const val LIBRARY_FOLDER = "library/{parentId}/{title}"
private const val PAGER_DOTS_TIMEOUT_MS = 1_800L

private fun libraryRoute(parentId: String, title: String): String =
    "library/${Uri.encode(parentId)}/${Uri.encode(title)}"

/** Player and Library in a horizontal pager at the root; nested screens swipe away back to them. */
@Composable
fun WearApp(link: PhoneLink) {
    val nav = rememberSwipeDismissableNavController()
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val ambient = LocalAmbient.current
    val np by link.nowPlaying.collectAsStateWithLifecycle()
    val linkState by link.link.collectAsStateWithLifecycle()
    val heard by link.heard.collectAsStateWithLifecycle()
    val showAmbient = ambient.active && np != null
    val canBrowseLibrary = linkState != Link.NoPhone && heard

    fun openLibraryRoot() {
        nav.popBackStack(PLAYER, inclusive = false)
        scope.launch { pagerState.animateScrollToPage(1) }
    }

    fun playFromLibrary(mediaId: String) {
        link.playItem(mediaId)
        nav.popBackStack(PLAYER, inclusive = false)
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    // At the root so a pause or track change buzzes on the queue, library, and More
    // screens too, not only while the player is the visible page.
    np?.let { PlaybackHapticsEffect(np = it) }
    // No pill behind the clock: the mesh runs right up to the bezel.
    AppScaffold(timeText = { TimeText(backgroundColor = Color.Transparent) }) {
        // Kept composed under the ambient player so waking up lands exactly
        // where it was. Alpha 0 is skipped at draw time, so it costs nothing
        // while the always-on screen is up.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (showAmbient) 0f else 1f }) {
        SwipeDismissableNavHost(navController = nav, startDestination = PLAYER) {
            composable(PLAYER) {
                var showDots by remember { mutableStateOf(false) }
                LaunchedEffect(canBrowseLibrary, pagerState.currentPage, pagerState.isScrollInProgress) {
                    if (!canBrowseLibrary) {
                        showDots = false
                        return@LaunchedEffect
                    }
                    showDots = true
                    if (!pagerState.isScrollInProgress) {
                        delay(PAGER_DOTS_TIMEOUT_MS)
                        showDots = false
                    }
                }
                val dotsAlpha by animateFloatAsState(
                    targetValue = if (showDots) 1f else 0f,
                    animationSpec = tween(durationMillis = if (showDots) 150 else 450),
                    label = "pagerDotsAlpha",
                )
                HorizontalPagerScaffold(
                    pagerState = pagerState,
                    pageIndicator = {
                        if (canBrowseLibrary && dotsAlpha > 0f) {
                            HorizontalPageIndicator(
                                pagerState = pagerState,
                                modifier = Modifier.graphicsLayer { alpha = dotsAlpha },
                            )
                        }
                    },
                ) {
                    HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = canBrowseLibrary,
                    ) { page ->
                        AnimatedPage(pageIndex = page, pagerState = pagerState) {
                            if (page == 0) {
                                PlayerRoute(
                                    link = link,
                                    focused = pagerState.currentPage == 0,
                                    openQueue = { nav.navigate(QUEUE) },
                                    openMore = { nav.navigate(MORE) },
                                    openLibrary = ::openLibraryRoot,
                                )
                            } else {
                                LibraryScreen(
                                    parentId = P.BROWSE_ROOT,
                                    title = stringResource(R.string.library),
                                    link = link,
                                    focused = pagerState.currentPage == 1,
                                    onOpenFolder = { id, title -> nav.navigate(libraryRoute(id, title)) },
                                    onPlayItem = ::playFromLibrary,
                                )
                            }
                        }
                    }
                }
            }
            composable(
                route = LIBRARY_FOLDER,
                arguments = listOf(
                    navArgument("parentId") { type = NavType.StringType },
                    navArgument("title") { type = NavType.StringType },
                ),
            ) { entry ->
                val parentId = entry.arguments?.getString("parentId")?.let(Uri::decode) ?: P.BROWSE_ROOT
                val folderTitle = entry.arguments?.getString("title")?.let(Uri::decode)
                    ?.ifBlank { stringResource(R.string.library) } ?: stringResource(R.string.library)
                LibraryScreen(
                    parentId = parentId,
                    title = folderTitle,
                    link = link,
                    onOpenFolder = { id, title -> nav.navigate(libraryRoute(id, title)) },
                    onPlayItem = ::playFromLibrary,
                )
            }
            composable(QUEUE) {
                val queue by link.queue.collectAsStateWithLifecycle()
                QueueScreen(
                    queue = queue,
                    playingId = np?.mediaId,
                    onRequest = link::requestQueue,
                    onPlay = { index ->
                        link.skipTo(index)
                        nav.popBackStack()
                    },
                )
            }
            composable(MORE) {
                MoreScreen(
                    np = np,
                    link = link,
                    onOpenOutput = { nav.navigate(OUTPUT) },
                )
            }
            composable(OUTPUT) {
                // Straight back to the player once a choice is made.
                OutputScreen(link = link, onDone = { nav.popBackStack(PLAYER, inclusive = false) })
            }
        }
        }
        np?.takeIf { showAmbient }?.let { AmbientPlayer(it, ambient) }
    }
}

@Composable
private fun PlayerRoute(
    link: PhoneLink,
    focused: Boolean,
    openQueue: () -> Unit,
    openMore: () -> Unit,
    openLibrary: () -> Unit,
) {
    val state by link.link.collectAsStateWithLifecycle()
    val heard by link.heard.collectAsStateWithLifecycle()
    val np by link.nowPlaying.collectAsStateWithLifecycle()
    val artwork by link.artwork.collectAsStateWithLifecycle()
    val volume by link.volume.collectAsStateWithLifecycle()
    val actions = remember(link, openLibrary, openQueue, openMore) {
        PlayerActions(
            togglePlay = link::togglePlay,
            next = link::next,
            previous = link::previous,
            volume = link::adjustVolume,
            seekTo = link::seekTo,
            openLibrary = openLibrary,
            openQueue = openQueue,
            openMore = openMore,
        )
    }

    ScreenScaffold {
        val playing = np
        when {
            // The last state the phone sent is still the best thing to show
            // while it is being asked again; only "no phone at all" replaces it.
            state == Link.NoPhone -> NoPhone(onRetry = link::retry)
            playing != null -> NowPlayingScreen(
                np = playing,
                artwork = artwork,
                volume = volume,
                actions = actions,
                focused = focused,
            )
            !heard -> Connecting()
            else -> NothingPlaying(onResume = link::togglePlay, onLibrary = openLibrary)
        }
    }
}

@Composable
private fun Connecting() {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.connecting), style = WearType.subtitle, color = Secondary)
        }
    }
}

@Composable
private fun NoPhone(onRetry: () -> Unit) {
    Message(
        title = stringResource(R.string.no_phone_title),
        body = stringResource(R.string.no_phone_body),
        action = stringResource(R.string.retry),
        onAction = onRetry,
        mesh = false,
    )
}

@Composable
private fun NothingPlaying(onResume: () -> Unit, onLibrary: () -> Unit) {
    Message(
        title = stringResource(R.string.nothing_playing),
        body = stringResource(R.string.nothing_playing_body),
        action = stringResource(R.string.library),
        onAction = onLibrary,
        mesh = true,
        secondaryAction = stringResource(R.string.resume),
        onSecondaryAction = onResume,
    )
}

@Composable
private fun Message(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
    mesh: Boolean,
    secondaryAction: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        if (mesh) MeshBackground(emptyList())
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp),
        ) {
            if (!mesh) {
                Icon(
                    painter = painterResource(R.drawable.ic_phone),
                    contentDescription = null,
                    tint = Secondary,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(title, style = WearType.title, color = Color.White, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(body, style = WearType.rowSub, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            if (secondaryAction != null && onSecondaryAction != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(text = action, onClick = onAction)
                    Pill(text = secondaryAction, onClick = onSecondaryAction, subtle = true)
                }
            } else {
                Pill(text = action, onClick = onAction)
            }
        }
    }
}

/** The phone app's primary button: white, black label, fully rounded. */
@Composable
private fun Pill(text: String, onClick: () -> Unit, subtle: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .graphicsLayer {
                scaleX = if (pressed) 0.95f else 1f
                scaleY = if (pressed) 0.95f else 1f
            }
            .clip(CircleShape)
            .background(if (subtle) Color.White.copy(alpha = 0.16f) else Color.White)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (subtle) 14.dp else 20.dp, vertical = 9.dp),
    ) {
        Text(text, style = WearType.button, color = if (subtle) Color.White else Color.Black, maxLines = 1)
    }
}
