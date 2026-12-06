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
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media as VlcMedia
import org.videolan.libvlc.MediaPlayer as VlcPlayer
import org.videolan.libvlc.util.VLCVideoLayout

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
        val sel = "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE}" +
            " AND ${MediaStore.MediaColumns.MIME_TYPE} IS NOT NULL AND ${MediaStore.MediaColumns.SIZE}>0)" +
            " OR (${MediaStore.MediaColumns.DISPLAY_NAME} LIKE '%.blk' AND ${MediaStore.MediaColumns.SIZE}>0)"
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
    val libVlc = remember { LibVLC(ctx.applicationContext, arrayListOf<String>()) }
    val player = remember { VlcPlayer(libVlc) }
    val afdHolder = remember { arrayOfNulls<android.content.res.AssetFileDescriptor>(1) }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var speed by remember { mutableStateOf(1f) }
    var repeat by remember { mutableStateOf(0) } // 0 = off, 1 = repeat queue, 2 = repeat this one
    var hw by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    var resumeAt by remember { mutableStateOf(0L) }
    var error by remember { mutableStateOf(false) }
    val repeatState by rememberUpdatedState(repeat)
    val hasNextState by rememberUpdatedState(hasNext)
    val nextState by rememberUpdatedState(onNext)

    DisposableEffect(player) {
        player.setEventListener { ev ->
            when (ev.type) {
                VlcPlayer.Event.EndReached -> {
                    if (repeatState == 2) tick++
                    else if (repeatState == 1 || hasNextState) { if (!hasNextState) tick++; nextState() }
                }
                VlcPlayer.Event.EncounteredError -> error = true
                else -> {}
            }
        }
        onDispose {
            try { player.setEventListener(null) } catch (_: Exception) {}
            try { player.stop() } catch (_: Exception) {}
            try { player.detachViews() } catch (_: Exception) {}
            try { player.release() } catch (_: Exception) {}
            try { libVlc.release() } catch (_: Exception) {}
            try { afdHolder[0]?.close() } catch (_: Exception) {}
        }
    }
    LaunchedEffect(m.uri, tick) {
        error = false
        try {
            try { afdHolder[0]?.close() } catch (_: Exception) {}
            val afd = ctx.contentResolver.openAssetFileDescriptor(m.uri, "r")
            afdHolder[0] = afd
            val media = if (afd != null) VlcMedia(libVlc, afd) else VlcMedia(libVlc, m.uri)
            media.setHWDecoderEnabled(hw, false)
            player.setMedia(media)
            media.release()
            player.play()
            player.setRate(speed)
            if (resumeAt > 0L) {
                delay(500)
                player.setTime(resumeAt)
                resumeAt = 0L
            }
        } catch (e: Exception) {
            error = true
        }
    }
    LaunchedEffect(player) {
        while (true) {
            pos = player.getTime().coerceAtLeast(0L)
            dur = player.getLength().coerceAtLeast(0L)
            playing = player.isPlaying()
            delay(400)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (m.kind == 0) {
                AndroidView(
                    factory = { c ->
                        VLCVideoLayout(c).also { l ->
                            l.keepScreenOn = true
                            player.attachViews(l, null, false, false)
                            player.setVideoScale(VlcPlayer.ScaleType.SURFACE_BEST_FIT)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text("🎵", fontSize = 96.sp)
            }
            if (error) {
                Text(
                    "This file could not be played.\nTry switching hardware decoding (HW) below.",
                    color = Color.White, modifier = Modifier.background(Color(0xCC000000)).padding(12.dp)
                )
            }
        }
        val max = maxOf(dur, 1L).toFloat()
        Slider(
            value = pos.toFloat().coerceIn(0f, max),
            onValueChange = { player.setTime(it.toLong()); pos = it.toLong() },
            valueRange = 0f..max,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(mmss(pos), color = Color.White, fontSize = 12.sp)
            Text(mmss(dur), color = Color.White, fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPrev) { Text("⏮", color = Color.White, fontSize = 22.sp) }
            TextButton(onClick = { player.setTime((player.getTime() - 10_000).coerceAtLeast(0L)) }) { Text("⏪10", color = Color.White) }
            Button(onClick = { if (player.isPlaying()) player.pause() else player.play() }) { Text(if (playing) "⏸" else "▶", fontSize = 22.sp) }
            TextButton(onClick = { player.setTime(player.getTime() + 10_000) }) { Text("10⏩", color = Color.White) }
            TextButton(onClick = onNext) { Text("⏭", color = Color.White, fontSize = 22.sp) }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            OutlinedButton(onClick = {
                speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; 2f -> 0.75f; else -> 1f }
                player.setRate(speed)
            }) { Text("${speed}x") }
            OutlinedButton(onClick = { repeat = (repeat + 1) % 3 }) {
                Text(listOf("Repeat: off", "Repeat: all", "Repeat: one")[repeat])
            }
            if (m.kind == 0) {
                OutlinedButton(onClick = { resumeAt = player.getTime(); hw = !hw; tick++ }) { Text(if (hw) "HW: on" else "HW: off") }
            }
        }
    }
}

// ---------------------------------------------------------------- .blk sights

class Blk(val name: String) {
    val vals = mutableListOf<Triple<String, String, String>>() // name, type, value
    val kids = mutableListOf<Blk>()
    fun v(n: String): String? = vals.firstOrNull { it.first == n }?.third
}

fun Blk.blocks(name: String): List<Blk> = kids.filter { it.name == name } + kids.flatMap { it.blocks(name) }
fun Blk.deep(name: String): String? = v(name) ?: kids.firstNotNullOfOrNull { it.deep(name) }

fun nums(s: String?): List<Float> = (s ?: "").split(',', ' ', '\t').mapNotNull { it.trim().toFloatOrNull() }
fun yes(s: String?, def: Boolean) = when (s?.trim()?.lowercase()) {
    "yes", "true", "on", "1" -> true
    "no", "false", "off", "0" -> false
    else -> def
}

// Parses the text form of a Gaijin .blk file: name:type=value  and  name { ... }
fun parseBlk(src: String): Blk {
    val root = Blk("root")
    val stack = ArrayList<Blk>()
    stack.add(root)
    var i = 0
    val n = src.length
    while (i < n) {
        val c = src[i]
        if (c.isWhitespace() || c == ';' || c == ',') { i++; continue }
        if (c == '/' && i + 1 < n && src[i + 1] == '/') { while (i < n && src[i] != '\n') i++; continue }
        if (c == '/' && i + 1 < n && src[i + 1] == '*') { val e = src.indexOf("*/", i + 2); i = if (e < 0) n else e + 2; continue }
        if (c == '}') { if (stack.size > 1) stack.removeAt(stack.size - 1); i++; continue }
        if (c == '{') { i++; continue }
        val s = i
        while (i < n && !src[i].isWhitespace() && src[i] !in ":{};=") i++
        val name = src.substring(s, i)
        if (name.isEmpty()) { i++; continue }
        var j = i
        while (j < n && src[j].isWhitespace()) j++
        if (j < n && src[j] == '{') {
            val b = Blk(name)
            stack[stack.size - 1].kids.add(b)
            stack.add(b)
            i = j + 1
        } else if (i < n && src[i] == ':') {
            i++
            val ts = i
            while (i < n && src[i] != '=' && src[i] != '\n' && src[i] != '{') i++
            val type = src.substring(ts, i).trim()
            if (i < n && src[i] == '=') i++
            while (i < n && (src[i] == ' ' || src[i] == '\t')) i++
            val value: String
            if (i < n && (src[i] == '"' || src[i] == '\'')) {
                val q = src[i]
                i++
                val vs = i
                while (i < n && src[i] != q) i++
                value = src.substring(vs, minOf(i, n))
                if (i < n) i++
            } else {
                val vs = i
                while (i < n && src[i] != '\n' && src[i] != ';' && src[i] != '}' && !(src[i] == '/' && i + 1 < n && src[i + 1] == '/')) i++
                value = src.substring(vs, i).trim()
            }
            stack[stack.size - 1].vals.add(Triple(name, type, value))
        }
    }
    return root
}

fun readText(c: Context, uri: Uri): String? {
    return try {
        val bytes = c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > 5_000_000) null
        else if (bytes.take(64).any { it.toInt() == 0 }) "BINARY"
        else String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
    } catch (e: Exception) { null }
}

// Draws the sight on a grey grid sheet. Units: mils. 1 screen unit = 25 mil, y grows downward.
fun DrawScope.drawSight(root: Blk, zoom: Float, off: Offset, showGrid: Boolean, colorMode: Int) {
    val ppm = size.width / 160f * zoom
    val ox = size.width / 2 + off.x
    val oy = size.height / 2 + off.y
    fun pt(x: Float, y: Float) = Offset(ox + x * ppm, oy + y * ppm)
    fun mil(x: Float, th: Boolean) = if (th) x else x * 25f

    drawRect(Color(0xFFC8C8C8))
    if (showGrid) {
        val cell = 5f
        val x0 = floor(-ox / ppm / cell).toInt()
        val x1 = ceil((size.width - ox) / ppm / cell).toInt()
        val y0 = floor(-oy / ppm / cell).toInt()
        val y1 = ceil((size.height - oy) / ppm / cell).toInt()
        if (x1 - x0 < 600 && y1 - y0 < 600) {
            for (gx in x0..x1) drawLine(Color(0xFF9A9A9A), Offset(ox + gx * cell * ppm, 0f), Offset(ox + gx * cell * ppm, size.height), 1f)
            for (gy in y0..y1) drawLine(Color(0xFF9A9A9A), Offset(0f, oy + gy * cell * ppm), Offset(size.width, oy + gy * cell * ppm), 1f)
        }
    }
    drawLine(Color(0xFF555555), Offset(ox, 0f), Offset(ox, size.height), 1.5f)
    drawLine(Color(0xFF555555), Offset(0f, oy), Offset(size.width, oy), 1.5f)

    val cc = nums(root.deep("crosshairColor"))
    val auto = if (cc.size >= 3) Color(
        cc[0].toInt().coerceIn(0, 255), cc[1].toInt().coerceIn(0, 255), cc[2].toInt().coerceIn(0, 255),
        (cc.getOrNull(3) ?: 255f).toInt().coerceIn(0, 255)
    ) else Color(31, 239, 31)
    val col = when (colorMode) {
        1 -> Color(31, 239, 31)
        2 -> Color(255, 30, 30)
        3 -> Color.Black
        4 -> Color.White
        else -> auto
    }
    val lm = root.deep("lineSizeMult")?.toFloatOrNull() ?: 1f
    val fm = root.deep("fontSizeMult")?.toFloatOrNull() ?: 1f
    val sw = maxOf(1.5f, 0.3f * ppm) * lm

    fun label(s: String, x: Float, y: Float, hMil: Float, align: Int) {
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = col.toArgb()
            textSize = (hMil * ppm).coerceAtLeast(8f)
            textAlign = when (align) {
                1 -> android.graphics.Paint.Align.LEFT
                2 -> android.graphics.Paint.Align.RIGHT
                else -> android.graphics.Paint.Align.CENTER
            }
        }
        val p = pt(x, y)
        drawContext.canvas.nativeCanvas.drawText(s, p.x, p.y + paint.textSize * 0.35f, paint)
    }

    if (yes(root.deep("drawCentralLineVert"), true)) drawLine(col, Offset(ox, 0f), Offset(ox, size.height), sw)
    if (yes(root.deep("drawCentralLineHorz"), true)) drawLine(col, Offset(0f, oy), Offset(size.width, oy), sw)

    for (b in root.blocks("drawLines")) for (l in b.kids.filter { it.name == "line" }) {
        val p = nums(l.v("line"))
        if (p.size < 4) continue
        val th = yes(l.v("thousandth"), false)
        drawLine(col, pt(mil(p[0], th), mil(p[1], th)), pt(mil(p[2], th), mil(p[3], th)), sw)
    }
    for (b in root.blocks("drawCircles")) for (c in b.kids.filter { it.name == "circle" }) {
        val th = yes(c.v("thousandth"), false)
        val pos = nums(c.v("pos"))
        val ctr = pt(mil(pos.getOrElse(0) { 0f }, th), mil(pos.getOrElse(1) { 0f }, th))
        val r = mil(c.v("diameter")?.toFloatOrNull() ?: 1f, th) / 2f * ppm
        val seg = nums(c.v("segment"))
        val a0 = seg.getOrElse(0) { 0f }
        val a1 = seg.getOrElse(1) { 360f }
        val thick = c.v("size")?.toFloatOrNull() ?: 1f
        drawArc(col, a0 - 90f, a1 - a0, false, Offset(ctr.x - r, ctr.y - r), Size(2 * r, 2 * r), style = Stroke(width = sw * thick))
    }
    for (b in root.blocks("drawTexts")) for (t in b.kids.filter { it.name == "text" }) {
        val th = yes(t.v("thousandth"), false)
        val pos = nums(t.v("pos"))
        val sz = t.v("size")?.toFloatOrNull() ?: 1f
        label(
            t.v("text") ?: "", mil(pos.getOrElse(0) { 0f }, th), mil(pos.getOrElse(1) { 0f }, th),
            2f * sz * fm, t.v("align")?.toIntOrNull() ?: 0
        )
    }
    for (b in root.blocks("drawQuads")) for (q in b.kids.filter { it.name == "quad" }) {
        val th = yes(q.v("thousandth"), false)
        val pts = listOf("tl", "tr", "br", "bl").mapNotNull { k ->
            nums(q.v(k)).takeIf { it.size >= 2 }?.let { pt(mil(it[0], th), mil(it[1], th)) }
        }
        if (pts.size >= 3) {
            val path = Path()
            path.moveTo(pts[0].x, pts[0].y)
            for (k in 1 until pts.size) path.lineTo(pts[k].x, pts[k].y)
            path.close()
            drawPath(path, col)
        }
    }
    val hs = nums(root.deep("crosshairHorVertSize"))
    val hs0 = hs.getOrElse(0) { 4f }
    val hs1 = hs.getOrElse(1) { 2f }
    for (b in root.blocks("crosshair_hor_ranges")) for (r in b.vals.filter { it.first == "range" }) {
        val v = nums(r.third)
        if (v.size < 2) continue
        val len = if (v[1] != 0f) hs0 else hs1
        drawLine(col, pt(v[0], 0f), pt(v[0], len), sw)
        if (v[1] != 0f) label(v[1].toInt().toString(), v[0], len + 2f, 1.8f * fm, 0)
    }
    // Ballistic range scales (approximate: no air drag, so real in-game marks sit lower)
    for (bl in root.blocks("ballistics")) for (bu in bl.kids.filter { it.name == "bullet" }) {
        val speed = bu.v("speed")?.toFloatOrNull() ?: 800f
        val dp = nums(bu.v("distancePos"))
        val dx = dp.getOrElse(0) { 0f } * 25f
        val mn = nums(bu.v("crosshairDistHorSizeMain"))
        val mn0 = mn.getOrElse(0) { 0.03f } * 25f
        val mn1 = mn.getOrElse(1) { 0.02f } * 25f
        val tp = nums(bu.v("textPos"))
        val tx = tp.getOrElse(0) { 0f } * 25f
        val ty = tp.getOrElse(1) { 0f } * 25f
        val ta = bu.v("textAlign")?.toIntOrNull() ?: 0
        val up = yes(bu.v("drawUpward"), false)
        val dl = ArrayList<List<Float>>()
        fun collect(b: Blk) {
            b.vals.filter { it.first == "distance" }.forEach { dl.add(nums(it.third)) }
            b.kids.filter { it.name == "distance" || it.name == "crosshair_distances" }.forEach { collect(it) }
        }
        bu.kids.filter { it.name == "crosshair_distances" }.forEach { collect(it) }
        for (d in dl) {
            if (d.isEmpty()) continue
            val dist = d[0]
            val lab = d.getOrElse(1) { 0f }
            val ext = d.getOrElse(2) { 0f }
            var y = 0.5f * 9.81f * dist / (speed * speed) * 1000f
            if (up) y = -y
            val len = mn0 + (if (lab != 0f) mn1 else 0f)
            val xl = dx - maxOf(ext, 0f) * 25f
            val xr = dx + len + maxOf(-ext, 0f) * 25f
            drawLine(col, pt(xl, y), pt(xr, y), sw)
            if (lab != 0f) {
                val tx0 = if (ta == 2) xr + tx else dx + tx
                label(lab.toInt().toString(), tx0, y + ty, 1.6f * fm, when (ta) { 1 -> 2; 2 -> 1; else -> 0 })
            }
        }
    }
}

@Composable
fun SightScreen(name: String, text: String, onClose: () -> Unit) {
    BackHandler { onClose() }
    val root = remember(text) { parseBlk(text) }
    var zoom by remember { mutableStateOf(1f) }
    var off by remember { mutableStateOf(Offset.Zero) }
    var grid by remember { mutableStateOf(true) }
    var raw by remember { mutableStateOf(false) }
    var colorMode by remember { mutableStateOf(0) }
    val nLines = root.blocks("drawLines").sumOf { b -> b.kids.count { it.name == "line" } }
    val nCircles = root.blocks("drawCircles").sumOf { b -> b.kids.count { it.name == "circle" } }
    val nTexts = root.blocks("drawTexts").sumOf { b -> b.kids.count { it.name == "text" } }
    val nScales = root.blocks("ballistics").sumOf { b -> b.kids.count { it.name == "bullet" } }
    Column(Modifier.fillMaxSize().background(Color(0xFF1B1B1F))) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🎯 " + name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("✕ Close", color = Color.White) }
        }
        if (raw) {
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp)) {
                Text(text, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        } else {
            Canvas(
                Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                    detectTransformGestures { _, pan, z, _ ->
                        zoom = (zoom * z).coerceIn(0.2f, 50f)
                        off = off + pan
                    }
                }
            ) { drawSight(root, zoom, off, grid, colorMode) }
        }
        Text(
            "lines $nLines · circles $nCircles · texts $nTexts · ballistic scales $nScales · grid = 5 mil · pinch to zoom, drag to move",
            color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({ zoom = (zoom * 1.25f).coerceAtMost(50f) }) { Text("＋") }
            OutlinedButton({ zoom = (zoom / 1.25f).coerceAtLeast(0.2f) }) { Text("－") }
            OutlinedButton({ zoom = 1f; off = Offset.Zero }) { Text("Reset view") }
            OutlinedButton({ grid = !grid }) { Text(if (grid) "Grid: on" else "Grid: off") }
            OutlinedButton({ colorMode = (colorMode + 1) % 5 }) { Text(listOf("Color: file", "Color: green", "Color: red", "Color: black", "Color: white")[colorMode]) }
            OutlinedButton({ raw = !raw }) { Text(if (raw) "Show sight" else "Show text") }
        }
    }
}

val SAMPLE_BLK = """
thousandth:t = "ussr"
fontSizeMult:r = 1.25
lineSizeMult:r = 1.5
crosshairColor:c = 31, 239, 31, 255
drawCentralLineVert:b = no
drawCentralLineHorz:b = no
crosshairHorVertSize:p2 = 0, 0

ballistics {
  bullet {
    bulletType:t = "apcbc_tank"
    speed:r = 624.0
    distancePos:p2 = 0.03, 0.0
    textAlign:i = 1
    textPos:p2 = -0.012, 0.0
    crosshairDistHorSizeMain:p2 = 0.0075, 0.0075
    crosshair_distances {
      distance:p3 = 200, 0, 0
      distance:p3 = 400, 0, 0
      distance:p3 = 600, 0, 0
      distance:p3 = 800, 0, 0
      distance:p3 = 1000, 10, 0.01
      distance:p3 = 1200, 0, 0
      distance:p3 = 1400, 0, 0
      distance:p3 = 1600, 0, 0
      distance:p3 = 1800, 0, 0
      distance:p3 = 2000, 20, 0.01
    }
  }
}

drawLines {
  line { line:p4 = 0, -1.0, 0, -0.018; move:b = false; }
  line { line:p4 = 0, 0.018, 0, 1.0; move:b = false; }
  line { line:p4 = -1.0, 0, -0.02, 0; }
  line { line:p4 = 0.02, 0, 1.0, 0; }
  line { line:p4 = -30, 0, -30, 10; thousandth:b = true; }
  line { line:p4 = -40, 0, -40, 10; thousandth:b = true; }
  line { line:p4 = -50, 0, -50, 10; thousandth:b = true; }
  line { line:p4 = 30, 0, 30, 10; thousandth:b = true; }
  line { line:p4 = 40, 0, 40, 10; thousandth:b = true; }
  line { line:p4 = 50, 0, 50, 10; thousandth:b = true; }
  line { line:p4 = -20, 0, -20, 4; thousandth:b = true; }
  line { line:p4 = 20, 0, 20, 4; thousandth:b = true; }
  line { line:p4 = -60, 0, -60, 5; thousandth:b = true; }
  line { line:p4 = 60, 0, 60, 5; thousandth:b = true; }
}
drawCircles {
  circle { pos:p2 = 0, 0; diameter:r = 4; size:r = 1; thousandth:b = yes; }
}
drawTexts {
  text { text:t = "40"; pos:p2 = -40, 14; size:r = 1; thousandth:b = yes; }
  text { text:t = "40"; pos:p2 = 40, 14; size:r = 1; thousandth:b = yes; }
}
"""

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
    var sight by remember { mutableStateOf<Pair<String, String>?>(null) }
    var ok by remember { mutableStateOf(granted(ctx)) }
    val writeHolder = remember { mutableStateOf<(android.content.IntentSender) -> Unit>({}) }

    fun reload() { if (granted(ctx)) all = query(ctx, otherOn) }
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()

    fun loadSight(uri: Uri, name: String) {
        val t = readText(ctx, uri)
        when {
            t == null -> toast("Couldn't read this file")
            t == "BINARY" -> Toast.makeText(
                ctx, "This is a compiled (binary) .blk. Unpack it to a text .blk first with a War Thunder BLK unpacker.",
                Toast.LENGTH_LONG
            ).show()
            else -> sight = name to t
        }
    }
    fun nameOf(uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "sight.blk"
    } catch (e: Exception) { "sight.blk" }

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

    val blkL = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSight(uri, nameOf(uri))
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
        if (m.kind == 3 && m.name.endsWith(".blk", true)) loadSight(m.uri, m.name)
        else if (m.kind == 3) openMedia(ctx, m)
        else {
            val list = shown.filter { it.kind == m.kind }
            playerQ = list to maxOf(0, list.indexOf(m))
        }
    }

    playerQ?.let { (queue, start) ->
        PlayerScreen(queue, start, loader) { playerQ = null }
        return
    }
    sight?.let { (n, t) ->
        SightScreen(n, t) { sight = null }
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("🎞️ Media Manager", fontSize = 22.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Search…") })
            OutlinedButton({ sort = (sort + 1) % 3 }) { Text(listOf("Newest", "Name", "Size")[sort]) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "🎬 Video", "🎵 Audio", "🖼 Images", "📄 Other", "⭐ Favs", "📁 Folders", "🎯 Sights").forEachIndexed { i, t ->
                FilterChip(selected = tab == i, onClick = { tab = i; folderSel = null }, label = { Text(t) })
            }
        }
        when {
            !ok -> Button({ permL.launch(perms()) }) { Text("Allow access to media files") }
            tab == 4 && !otherOn -> Button({
                otherOn = true; prefs.edit().putBoolean("other", true).apply(); reload()
            }) { Text("Scan documents, archives and other files") }
            tab == 7 -> {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ blkL.launch(arrayOf("*/*")) }) { Text("📂 Open a .blk sight file…") }
                    OutlinedButton({ sight = "example_sight.blk" to SAMPLE_BLK }) { Text("Try an example sight") }
                    Text("Shows text .blk sights (like War Thunder's UserSights files) on a mil grid sheet.", fontSize = 12.sp)
                    if (!otherOn) {
                        Button({ otherOn = true; prefs.edit().putBoolean("other", true).apply(); reload() }) { Text("Scan phone for .blk files") }
                    } else {
                        val blks = all.filter { it.kind == 3 && it.name.endsWith(".blk", true) }
                        if (blks.isEmpty()) Text("The scan found no .blk files. Use “Open a .blk sight file…” instead.", fontSize = 12.sp)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(blks, key = { it.uri.toString() }) { m ->
                                Card(Modifier.fillMaxWidth().clickable { loadSight(m.uri, m.name) }) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text("🎯 " + m.name, fontSize = 14.sp)
                                        Text(m.folder, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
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
                                Text(
                                    fmt(m.size) + " · " + (if (m.mime.isNotEmpty()) m.mime.substringAfter('/') else m.name.substringAfterLast('.', "")).uppercase(),
                                    fontSize = 11.sp
                                )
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
