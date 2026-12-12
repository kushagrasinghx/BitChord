package com.music.bitchord.ui.components

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.CollectionCover
import com.music.bitchord.data.CollectionCoverKey
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.PlaylistCoverStore
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.CollectionArtworkOverride
import com.music.bitchord.ui.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

import kotlinx.coroutines.launch

/** The downloaded copy uses the same artwork as the source collection. */
internal fun collectionSourceId(browseId: String): String = Downloads.recordIdOf(browseId) ?: browseId

internal fun collectionCoverKey(browseId: String?, type: BrowseType? = null): CollectionCoverKey? {
    val id = browseId?.takeIf { it.isNotBlank() } ?: return null
    val sourceId = collectionSourceId(id)
    val kind = type?.takeUnless { it == BrowseType.OTHER } ?: MainViewModel.browseTypeOf(id)
    return when {
        kind == BrowseType.ALBUM -> CollectionCoverKey.album(sourceId)
        kind == BrowseType.PLAYLIST && sourceId != "VL" && sourceId != Downloads.PLAYLIST_PREFIX &&
            !OfflinePlaylists.isLikedPage(sourceId) && sourceId != OfflinePlaylists.PREFIX ->
            CollectionCoverKey.playlist(sourceId)
        else -> null
    }
}

@Composable
internal fun observeCollectionCover(key: CollectionCoverKey?): CollectionCover? {
    if (key == null) return null
    val coverFlow = remember(key) {
        combine(PlaylistCoverStore.covers, PlaylistCoverStore.albumAliases) { covers, aliases ->
            covers[aliases[key] ?: key]
        }.distinctUntilChanged()
    }
    return key(key) {
        coverFlow.collectAsStateWithLifecycle(
            initialValue = PlaylistCoverStore.covers.value[PlaylistCoverStore.resolveKey(key)],
        ).value
    }
}

@Composable
internal fun rememberCollectionCover(key: CollectionCoverKey?): CollectionArtworkOverride? {
    if (key == null) return null
    val cover = observeCollectionCover(key)
    return remember(key, cover) {
        cover?.takeIf { it.readable }?.let { value ->
            CollectionArtworkOverride(Uri.fromFile(value.file).toString()) {
                PlaylistCoverStore.markUnreadable(PlaylistCoverStore.resolveKey(key), value)
            }
        }
    }
}

internal class CollectionCoverEditor(
    val pick: (CollectionCoverKey, Boolean) -> Unit,
    val remove: (CollectionCoverKey) -> Unit,
)

/** The launcher stays composed after the menu closes, including during activity recreation. */
@Composable
internal fun rememberCollectionCoverEditor(account: Pair<String?, String?>): CollectionCoverEditor {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The account is relevant only for remote playlist edits. A channel switch
    // while the picker is away must not complete that previous edit.
    var pendingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAccount by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingProfile by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRemote by rememberSaveable { mutableStateOf(false) }
    val reportError = { Toast.makeText(context, R.string.custom_cover_failed, Toast.LENGTH_SHORT).show() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val key = pendingKey?.let(CollectionCoverKey::fromDirectory)
        val valid = !pendingRemote || (pendingAccount == account.first && pendingProfile == account.second)
        pendingKey = null
        pendingRemote = false
        pendingAccount = null
        pendingProfile = null
        if (uri != null && key != null && valid) scope.launch {
            try {
                PlaylistCoverStore.set(context.applicationContext, key, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                reportError()
            }
        }
    }
    return CollectionCoverEditor(
        pick = { key, remote ->
            if (pendingKey == null) {
                pendingKey = key.digest
                pendingRemote = remote
                pendingAccount = account.first
                pendingProfile = account.second
                try {
                    launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    pendingKey = null
                    reportError()
                }
            }
        },
        remove = { key ->
            scope.launch {
                try {
                    PlaylistCoverStore.remove(context.applicationContext, key)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    reportError()
                }
            }
        },
    )
}
