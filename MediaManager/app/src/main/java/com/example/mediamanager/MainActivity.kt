package com.example.mediamanager

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.core.content.ContextCompat
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder

// kind: 0 = video, 1 = audio, 2 = image
data class Media(val uri: Uri, val name: String, val size: Long, val kind: Int, val mime: String, val added: Long)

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
fun query(c: Context): List<Media> {
    val out = mutableListOf<Media>()
    val cols = arrayOf(
        MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED
    )
    fun scan(base: Uri, kind: Int) {
        try {
            c.contentResolver.query(base, cols, null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    out.add(Media(ContentUris.withAppendedId(base, id), cur.getString(1) ?: "?", cur.getLong(2), kind, cur.getString(3) ?: "", cur.getLong(4)))
                }
            }
        } catch (_: Exception) {}
    }
    scan(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 0)
    scan(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 1)
    scan(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 2)
    return out
}

fun fmt(b: Long) = if (b > 1_000_000) "%.1f MB".format(b / 1e6) else "${maxOf(1L, b / 1000)} KB"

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

@Composable
fun App() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("mm", Context.MODE_PRIVATE) }
    var all by remember { mutableStateOf(listOf<Media>()) }
    var favs by remember { mutableStateOf((prefs.getStringSet("favs", emptySet()) ?: emptySet()).toSet()) }
    var tab by remember { mutableStateOf(0) }
    var q by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(0) }
    var sel by remember { mutableStateOf<Media?>(null) }
    var confirm by remember { mutableStateOf<Media?>(null) }
    var pending by remember { mutableStateOf<Media?>(null) }
    var ok by remember { mutableStateOf(granted(ctx)) }

    fun reload() { if (granted(ctx)) all = query(ctx) }

    val permL = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ok = granted(ctx); reload()
    }
    val delL = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (Build.VERSION.SDK_INT == 29 && r.resultCode == Activity.RESULT_OK) {
            pending?.let { try { ctx.contentResolver.delete(it.uri, null, null) } catch (_: Exception) {} }
        }
        pending = null; reload()
    }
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
            } else Toast.makeText(ctx, "Can't delete this file", Toast.LENGTH_SHORT).show()
        }
    }

    val loader = remember {
        ImageLoader.Builder(ctx).components {
            if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
            add(VideoFrameDecoder.Factory())
        }.build()
    }

    val shown = all.filter {
        (tab == 0 || (tab == 4 && it.uri.toString() in favs) || (tab in 1..3 && it.kind == tab - 1)) &&
            it.name.contains(q, true)
    }.let { l ->
        when (sort) {
            1 -> l.sortedBy { it.name.lowercase() }
            2 -> l.sortedByDescending { it.size }
            else -> l.sortedByDescending { it.added }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("🎞️ Media Manager", fontSize = 22.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Search…") })
            OutlinedButton({ sort = (sort + 1) % 3 }) { Text(listOf("Newest", "Name", "Size")[sort]) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "🎬 Video", "🎵 Audio", "🖼 Images", "⭐ Favs").forEachIndexed { i, t ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(t) })
            }
        }
        when {
            !ok -> Button({ permL.launch(perms()) }) { Text("Allow access to media files") }
            shown.isEmpty() -> Text("No files found.")
            else -> LazyVerticalGrid(
                GridCells.Adaptive(140.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(shown, key = { it.uri.toString() }) { m ->
                    Card(Modifier.clickable { sel = m }) {
                        Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                            if (m.kind == 1) Text("🎵", fontSize = 36.sp)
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

    sel?.let { m ->
        val fav = m.uri.toString() in favs
        AlertDialog(
            onDismissRequest = { sel = null },
            title = { Text(m.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    TextButton({ openMedia(ctx, m) }) { Text("▶ Open") }
                    TextButton({ shareMedia(ctx, m) }) { Text("Share") }
                    TextButton({
                        val n = if (fav) favs - m.uri.toString() else favs + m.uri.toString()
                        favs = n; prefs.edit().putStringSet("favs", n).apply(); sel = null
                    }) { Text(if (fav) "★ Unfavorite" else "☆ Favorite") }
                    TextButton({ sel = null; confirm = m }) { Text("Delete from phone") }
                }
            },
            confirmButton = { TextButton({ sel = null }) { Text("Close") } }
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
