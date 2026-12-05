package com.example.mediamanager

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.delay
import java.io.File

// kind: 0 = video, 1 = audio, 2 = image, 3 = other (documents, archives, ...)
data class Media(
    val uri: Uri, val name: String, val size: Long, val kind: Int,
    val mime: String, val added: Long, val folder: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val orange = Color(0xFFFF6A00)
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme(primary = orange) else lightColorScheme(primary = orange)
            ) { Surface(Modifier.fillMaxSize()) { App() } }
        }
    }
}

fun perms(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(
        Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_IMAGES
    )
    Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

fun granted(c: Context) = perms().all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

// Reads the phone's media index. Nothing is copied: files stay where they are.
fun query(c: Context, other: Boolean): List<Media> {
    val out = mutableListOf<Media>()
    val cols = arrayOf(
        MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATA
    )
    fun scan(base: Uri, kind: Int, sel: String?) {
        try {
            c.contentResolver.query(base, cols, sel, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val name = cur.getString(1) ?: "?"
                    if (kind == 3 && name.startsWith(".")) continue
                    val path = cur.getString(5) ?: ""
                    val folder = path.substringBeforeLast('/', "").removePrefix("/storage/emulated/0/").ifEmpty { "(other)" }
                    val id = cur.getLong(0)
                    out.add(Media(ContentUris.withAppendedId(base, id), name, cur.getLong(2), kind, cur.getString(3) ?: "", cur.getLong(4), folder))
                }
            }
        } catch (_: Exception) {}
    }
    scan(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 0, null)
    scan(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 1, null)
    scan(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 2, null)
    if (other) {
        val sel = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE}" +
            " AND ${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL AND ${MediaStore.MediaColumns.SIZE}>0"
        scan(MediaStore.Files.getContentUri("external"), 3, sel)
    }
    return out
}

fun pathOf(c: Context, uri: Uri): String? = try {
    c.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
} catch (e: Exception) { null }

fun fmt(b: Long) = if (b > 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1L, b / 1000)} KB"

fun mmss(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

fun openMedia(c: Context, m: Media) {
    try {
        c.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(m.uri, m.mime.ifEmpty { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: Exception) {
        Toast.makeText(c, "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

fun shareMedia(c: Context, m: Media) {
    val i = Intent(Intent.ACTION_SEND).setType(m.mime.ifEmpty { "*/*" })
        .putExtra(Intent.EXTRA_STREAM, m.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    c.startActivity(Intent.createChooser(i, null))
}

// ---------------------------------------------------------------- built-in player / viewer

@Composable
fun PlayerScreen(queue: List<Media>, start: Int, loader: ImageLoader, onClose: () -> Unit) {
    var index by remember { mutableStateOf(start) }
    val m = queue[index]
    BackHandler { onClose() }
    val next = { index = (index + 1) % queue.size }
    val prev = { index = (index - 1 + queue.size) % queue.size }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(m.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("✕ Close", color = Color.White) }
        }
        if (m.kind == 2) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                AsyncImage(
                    model = m.uri, imageLoader = loader, contentDescription = null,
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()
                )
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = prev) { Text("⏮ Prev", color = Color.White) }
                Text("${index + 1} / ${queue.size}", color = Color.White)
                TextButton(onClick = next) { Text("Next ⏭", color = Color.White) }
            }
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AvPlayer(m, index < queue.size - 1, prev, next)
            }
        }
    }
}

@Composable
fun AvPlayer(m: Media, hasNext: Boolean, onPrev: () -> Unit, onNext: () -> Unit) {
    val ctx = LocalContext.current
    val player = remember { ExoPlayer.Builder(ctx).build() }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var speed by remember { mutableStateOf(1f) }
    var repeat by remember { mutableStateOf(0) } // 0 = off, 1 = repeat queue, 2 = repeat this one
    var ratio by remember { mutableStateOf(16f / 9f) }
    val repeatState by rememberUpdatedState(repeat)
    val hasNextState by rememberUpdatedState(hasNext)
    val nextState by rememberUpdatedState(onNext)

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && (repeatState == 1 || hasNextState)) nextState()
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0 && videoSize.width > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    LaunchedEffect(m.uri) {
        player.setMediaItem(MediaItem.fromUri(m.uri))
        player.prepare()
        player.playWhenReady = true
    }
    LaunchedEffect(player) {
        while (true) {
            pos = player.currentPosition
            dur = player.duration.coerceAtLeast(0L)
            playing = player.isPlaying
            delay(400)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (m.kind == 0) {
                AndroidView(
                    factory = { c -> SurfaceView(c).also { it.keepScreenOn = true; player.setVideoSurfaceView(it) } },
                    modifier = Modifier.aspectRatio(ratio)
                )
            } else {
                Text("🎵", fontSize = 96.sp)
            }
        }
        val max = maxOf(dur, 1L).toFloat()
        Slider(
            value = pos.toFloat().coerceIn(0f, max),
            onValueChange = { player.seekTo(it.toLong()); pos = it.toLong() },
            valueRange = 0f..max,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(mmss(pos), color = Color.White, fontSize = 12.sp)
            Text(mmss(dur), color = Color.White, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPrev) { Text("⏮", color = Color.White, fontSize = 22.sp) }
            TextButton(onClick = { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0L)) }) { Text("⏪10", color = Color.White) }
            Button(onClick = { if (player.isPlaying) player.pause() else player.play() }) { Text(if (playing) "⏸" else "▶", fontSize = 22.sp) }
            TextButton(onClick = { player.seekTo((player.currentPosition + 10_000).coerceAtMost(maxOf(dur, 0L))) }) { Text("10⏩", color = Color.White) }
            TextButton(onClick = onNext) { Text("⏭", color = Color.White, fontSize = 22.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            OutlinedButton(onClick = {
                speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; 2f -> 0.75f; else -> 1f }
                player.setPlaybackSpeed(speed)
            }) { Text("Speed ${speed}x") }
            OutlinedButton(onClick = {
                repeat = (repeat + 1) % 3
                player.repeatMode = if (repeat == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }) { Text(listOf("Repeat: off", "Repeat: all", "Repeat: one")[repeat]) }
        }
    }
}

// ---------------------------------------------------------------- main screen

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("mm", Context.MODE_PRIVATE) }
    var all by remember { mutableStateOf(listOf<Media>()) }
    var favs by remember { mutableStateOf((prefs.getStringSet("favs", emptySet()) ?: emptySet()).toSet()) }
    var otherOn by remember { mutableStateOf(prefs.getBoolean("other", false)) }
    var tab by remember { mutableStateOf(0) }
    var folderSel by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(0) }
    var sel by remember { mutableStateOf<Media?>(null) }
    var confirm by remember { mutableStateOf<Media?>(null) }
    var pending by remember { mutableStateOf<Media?>(null) }
    var renaming by remember { mutableStateOf<Media?>(null) }
    var renameText by remember { mutableStateOf("") }
    var pendingRename by remember { mutableStateOf<Pair<Media, String>?>(null) }
    var playerQ by remember { mutableStateOf<Pair<List<Media>, Int>?>(null) }
    var ok by remember { mutableStateOf(granted(ctx)) }
    val writeHolder = remember { mutableStateOf<(android.content.IntentSender) -> Unit>({}) }

    fun reload() { if (granted(ctx)) all = query(ctx, otherOn) }
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()

    fun rename(m: Media, newName: String, retry: Boolean) {
        try {
            if (Build.VERSION.SDK_INT <= 28) {
                val path = pathOf(ctx, m.uri)
                if (path != null) {
                    val f = File(path)
                    val t = File(f.parentFile, newName)
                    if (f.renameTo(t)) {
                        MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath, t.absolutePath), null, null)
                        reload(); return
                    }
                }
                toast("Can't rename this file"); return
            }
            val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            ctx.contentResolver.update(m.uri, v, null, null)
            reload()
        } catch (e: SecurityException) {
            if (retry) { toast("Rename was not allowed"); return }
            pendingRename = m to newName
            val sender = when {
                Build.VERSION.SDK_INT >= 30 -> MediaStore.createWriteRequest(ctx.contentResolver, listOf(m.uri)).intentSender
                Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                else -> null
            }
            if (sender != null) writeHolder.value(sender) else toast("Can't rename this file")
        } catch (e: Exception) {
            toast("Rename failed")
        }
    }

    val permL = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ok = granted(ctx); reload()
    }
    val delL = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (Build.VERSION.SDK_INT == 29 && r.resultCode == Activity.RESULT_OK) {
            pending?.let { try { ctx.contentResolver.delete(it.uri, null, null) } catch (_: Exception) {} }
        }
        pending = null; reload()
    }
    val writeL = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val p = pendingRename
        pendingRename = null
        if (r.resultCode == Activity.RESULT_OK && p != null) rename(p.first, p.second, true)
    }
    writeHolder.value = { s -> writeL.launch(IntentSenderRequest.Builder(s).build()) }

    LaunchedEffect(Unit) { if (ok) reload() else permL.launch(perms()) }

    fun del(m: Media) {
        pending = m
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = MediaStore.createDeleteRequest(ctx.contentResolver, listOf(m.uri))
                delL.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                ctx.contentResolver.delete(m.uri, null, null); pending = null; reload()
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                delL.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            } else toast("Can't delete this file")
        }
    }

    val loader = remember {
        ImageLoader.Builder(ctx).components {
            if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
            add(VideoFrameDecoder.Factory())
        }.build()
    }

    val shown = all.filter {
        (tab == 0 || (tab == 5 && it.uri.toString() in favs) || (tab in 1..4 && it.kind == tab - 1) ||
            (tab == 6 && it.folder == folderSel)) && it.name.contains(q, true)
    }.let { l ->
        when (sort) {
            1 -> l.sortedBy { it.name.lowercase() }
            2 -> l.sortedByDescending { it.size }
            else -> l.sortedByDescending { it.added }
        }
    }

    fun play(m: Media) {
        if (m.kind == 3) openMedia(ctx, m)
        else {
            val list = shown.filter { it.kind == m.kind }
            playerQ = list to maxOf(0, list.indexOf(m))
        }
    }

    playerQ?.let { (queue, start) ->
        PlayerScreen(queue, start, loader) { playerQ = null }
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("🎞️ Media Manager", fontSize = 22.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Search…") })
            OutlinedButton({ sort = (sort + 1) % 3 }) { Text(listOf("Newest", "Name", "Size")[sort]) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "🎬 Video", "🎵 Audio", "🖼 Images", "📄 Other", "⭐ Favs", "📁 Folders").forEachIndexed { i, t ->
                FilterChip(selected = tab == i, onClick = { tab = i; folderSel = null }, label = { Text(t) })
            }
        }
        when {
            !ok -> Button({ permL.launch(perms()) }) { Text("Allow access to media files") }
            tab == 4 && !otherOn -> Button({
                otherOn = true; prefs.edit().putBoolean("other", true).apply(); reload()
            }) { Text("Scan documents, archives and other files") }
            tab == 6 && folderSel == null -> {
                val groups = all.groupBy { it.folder }.toList().sortedBy { it.first.lowercase() }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(groups, key = { it.first }) { g ->
                        Card(Modifier.fillMaxWidth().clickable { folderSel = g.first }) {
                            Column(Modifier.padding(12.dp)) {
                                Text("📁 " + g.first, fontSize = 14.sp)
                                Text("${g.second.size} files · ${fmt(g.second.sumOf { it.size })}", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            else -> {
                if (tab == 6) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ folderSel = null }) { Text("← Folders") }
                        Text(folderSel ?: "", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (tab in 1..2 && shown.isNotEmpty()) {
                    Row {
                        TextButton({
                            val l = shown.filter { it.kind == tab - 1 }
                            if (l.isNotEmpty()) playerQ = l to 0
                        }) { Text("▶ Play all") }
                        TextButton({
                            val l = shown.filter { it.kind == tab - 1 }.shuffled()
                            if (l.isNotEmpty()) playerQ = l to 0
                        }) { Text("🔀 Shuffle") }
                    }
                }
                Text("${shown.size} files · ${fmt(shown.sumOf { it.size })}", fontSize = 12.sp)
                if (shown.isEmpty()) Text("No files found.")
                else LazyVerticalGrid(
                    GridCells.Adaptive(140.dp),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(shown, key = { it.uri.toString() }) { m ->
                        Card(Modifier.combinedClickable(onClick = { play(m) }, onLongClick = { sel = m })) {
                            Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                                if (m.kind == 1) Text("🎵", fontSize = 36.sp)
                                else if (m.kind == 3) Text("📄", fontSize = 36.sp)
                                else AsyncImage(
                                    model = m.uri, imageLoader = loader, contentDescription = null,
                                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                                )
                            }
                            Column(Modifier.padding(8.dp)) {
                                Text(
                                    (if (m.uri.toString() in favs) "⭐ " else "") + m.name,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp
                                )
                                Text(fmt(m.size) + " · " + m.mime.substringAfter('/').uppercase(), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    sel?.let { m ->
        val fav = m.uri.toString() in favs
        AlertDialog(
            onDismissRequest = { sel = null },
            title = { Text(m.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Text(m.folder + " · " + fmt(m.size), fontSize = 12.sp)
                    if (m.kind <= 2) TextButton({ sel = null; play(m) }) { Text("▶ Play / View here") }
                    TextButton({ openMedia(ctx, m) }) { Text("Open with another app") }
                    TextButton({ shareMedia(ctx, m) }) { Text("Share") }
                    TextButton({
                        val n = if (fav) favs - m.uri.toString() else favs + m.uri.toString()
                        favs = n; prefs.edit().putStringSet("favs", n).apply(); sel = null
                    }) { Text(if (fav) "★ Unfavorite" else "☆ Favorite") }
                    TextButton({ sel = null; renameText = m.name; renaming = m }) { Text("Rename…") }
                    TextButton({ sel = null; confirm = m }) { Text("Delete from phone") }
                }
            },
            confirmButton = { TextButton({ sel = null }) { Text("Close") } }
        )
    }

    renaming?.let { m ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val n = renameText.trim()
                    renaming = null
                    if (n.isNotEmpty() && n != m.name) rename(m, n, false)
                }) { Text("Rename") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } }
        )
    }

    confirm?.let { m ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete permanently?") },
            text = { Text("“${m.name}” will be deleted from your phone, not just from this app.") },
            confirmButton = { TextButton({ confirm = null; del(m) }) { Text("Delete") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } }
        )
    }
}
