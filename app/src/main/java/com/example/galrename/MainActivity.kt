package com.example.galrename

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Media(val id: Long, val uri: Uri, val name: String, val bucket: String, val isVideo: Boolean)

data class Opts(
    val baseName: String = "", val find: String = "", val replace: String = "",
    val prefix: String = "", val suffix: String = "", val case: Int = 0,
    val numbering: Boolean = false, val start: Int = 1, val digits: Int = 3,
    val ext: String = ""
)

data class PlanRow(val item: Media, val newName: String, val mime: String?, val error: String?)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

fun perms(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

fun hasPermission(ctx: Context) =
    perms().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

fun loadMedia(ctx: Context): List<Media> {
    val out = ArrayList<Media>()
    val proj = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        MediaStore.Files.FileColumns.MEDIA_TYPE
    )
    val sel = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=? OR ${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"
    val args = arrayOf(
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
    )
    ctx.contentResolver.query(
        MediaStore.Files.getContentUri("external"), proj, sel, args,
        "${MediaStore.MediaColumns.DATE_ADDED} DESC"
    )?.use { c ->
        val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
        while (c.moveToNext()) {
            val id = c.getLong(iId)
            val video = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            out.add(Media(id, ContentUris.withAppendedId(base, id), c.getString(iName) ?: "", c.getString(iBucket) ?: "Other", video))
        }
    }
    return out
}

fun newName(m: Media, idx: Int, o: Opts): String {
    val dot = m.name.lastIndexOf('.')
    var base = if (dot > 0) m.name.substring(0, dot) else m.name
    var ext = if (dot > 0) m.name.substring(dot + 1) else ""
    if (o.baseName.isNotBlank()) base = o.baseName
    if (o.find.isNotEmpty()) base = base.replace(o.find, o.replace)
    base = when (o.case) { 1 -> base.uppercase(); 2 -> base.lowercase(); else -> base }
    base = o.prefix + base + o.suffix
    if (o.numbering) base += "_" + (o.start + idx).toString().padStart(o.digits, '0')
    val ne = o.ext.trim().trimStart('.')
    if (ne.isNotEmpty()) ext = ne
    return if (ext.isEmpty()) base else "$base.$ext"
}

fun buildPlan(sel: List<Media>, all: List<Media>, o: Opts): List<PlanRow> {
    val sorted = sel.sortedBy { it.name.lowercase() }
    val selIds = sel.map { it.id }.toSet()
    val taken = all.filter { it.id !in selIds }.map { it.bucket + "/" + it.name.lowercase() }.toHashSet()
    val names = sorted.mapIndexed { i, m -> newName(m, i, o) }
    val counts = HashMap<String, Int>()
    sorted.forEachIndexed { i, m ->
        val k = m.bucket + "/" + names[i].lowercase()
        counts[k] = (counts[k] ?: 0) + 1
    }
    return sorted.mapIndexed { i, m ->
        val n = names[i]
        var err: String? = null
        var mime: String? = null
        if (n.isBlank() || n.startsWith(".")) err = "Invalid name"
        else if (n.any { it in "/\\:*?\"<>|" }) err = "Invalid character"
        val oldExt = m.name.substringAfterLast('.', "").lowercase()
        val newExt = n.substringAfterLast('.', "").lowercase()
        if (err == null && newExt != oldExt) {
            mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(newExt)
            val ok = mime != null && ((mime.startsWith("video/") && m.isVideo) || (mime.startsWith("image/") && !m.isVideo))
            if (!ok) err = ".$newExt not allowed for this file type"
        }
        val key = m.bucket + "/" + n.lowercase()
        if (err == null && n != m.name && (key in taken || (counts[key] ?: 0) > 1)) err = "Name already exists"
        PlanRow(m, n, mime, err)
    }
}

fun applyRenames(ctx: Context, plan: List<PlanRow>): Int {
    var ok = 0
    for (p in plan) {
        try {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, p.newName)
                p.mime?.let { put(MediaStore.MediaColumns.MIME_TYPE, it) }
            }
            if (ctx.contentResolver.update(p.item.uri, cv, null, null) > 0) ok++
        } catch (e: Exception) { }
    }
    return ok
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val loader = remember { ImageLoader.Builder(ctx).components { add(VideoFrameDecoder.Factory()) }.build() }
    var items by remember { mutableStateOf<List<Media>>(emptyList()) }
    var hasPerm by remember { mutableStateOf(hasPermission(ctx)) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var album by remember { mutableStateOf<String?>(null) }
    var showRename by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<PlanRow>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    fun reload() { scope.launch { items = withContext(Dispatchers.IO) { loadMedia(ctx) } } }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerm = hasPermission(ctx)
        if (hasPerm) reload()
    }
    val writeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            scope.launch {
                busy = true
                val n = withContext(Dispatchers.IO) { applyRenames(ctx, pending) }
                Toast.makeText(ctx, "$n of ${pending.size} renamed", Toast.LENGTH_LONG).show()
                selected = emptySet(); showRename = false; busy = false
                reload()
            }
        } else Toast.makeText(ctx, "Cancelled", Toast.LENGTH_SHORT).show()
    }
    var deletePending by remember { mutableStateOf(0) }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            Toast.makeText(ctx, "$deletePending file delete hoyeche", Toast.LENGTH_LONG).show()
            selected = emptySet()
            reload()
        } else Toast.makeText(ctx, "Cancelled", Toast.LENGTH_SHORT).show()
    }
    fun deleteSelected() {
        val uris = items.filter { it.id in selected }.map { it.uri }
        if (uris.isEmpty()) return
        deletePending = uris.size
        val pi = MediaStore.createDeleteRequest(ctx.contentResolver, uris)
        deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
    }

    LaunchedEffect(Unit) { if (hasPerm) reload() else permLauncher.launch(perms()) }

    val visible = remember(items, album) { if (album == null) items else items.filter { it.bucket == album } }
    val albums = remember(items) { items.map { it.bucket }.distinct().sorted() }

    BackHandler(enabled = showRename) { showRename = false }
    BackHandler(enabled = !showRename && selected.isNotEmpty()) { selected = emptySet() }

    if (showRename) {
        RenameScreen(
            sel = items.filter { it.id in selected }, all = items, busy = busy,
            onBack = { showRename = false },
            onApply = { rows ->
                val changed = rows.filter { it.newName != it.item.name }
                if (changed.isEmpty()) return@RenameScreen
                pending = changed
                val pi = MediaStore.createWriteRequest(ctx.contentResolver, changed.map { it.item.uri })
                writeLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected.isEmpty()) {
                Text("Gallery", fontSize = 22.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
            } else {
                IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, null) }
                Text("${selected.size} selected", modifier = Modifier.weight(1f))
                TextButton(onClick = { selected = selected + visible.map { it.id } }) { Text("All") }
                Button(onClick = { showRename = true }) { Text("Rename") }
                Spacer(Modifier.width(6.dp))
                Button(
                    onClick = { showDeleteConfirm = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) { Text("Delete") }
            }
        }
        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text("${selected.size} ta file delete korben?") },
                text = { Text("Ei kaj undo kora jabe na.") },
                confirmButton = {
                    TextButton(onClick = { showDeleteConfirm = false; deleteSelected() }) {
                        Text("Delete", color = Color(0xFFD32F2F))
                    }
                },
                dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } }
            )
        }
        if (!hasPerm) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Photos/videos permission lagbe")
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(perms()) }) { Text("Allow") }
            }
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = album == null, onClick = { album = null }, label = { Text("All") }) }
                items(albums) { a -> FilterChip(selected = album == a, onClick = { album = a }, label = { Text(a) }) }
            }
            Spacer(Modifier.height(6.dp))
            MediaGrid(visible, selected, loader, { selected = it }, Modifier.fillMaxSize())
        }
    }
}

@Composable
fun MediaGrid(items: List<Media>, selected: Set<Long>, loader: ImageLoader, onSelection: (Set<Long>) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val state = rememberLazyGridState()
    val itemsNow by rememberUpdatedState(items)
    val selNow by rememberUpdatedState(selected)
    val onSel by rememberUpdatedState(onSelection)

    fun indexAt(p: Offset): Int? = state.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width &&
            p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }?.index

    LazyVerticalGrid(
        columns = GridCells.Fixed(4), state = state,
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(onTap = { p ->
                    val i = indexAt(p)
                    if (i != null && i < itemsNow.size) {
                        val m = itemsNow[i]
                        if (selNow.isNotEmpty()) {
                            onSel(if (m.id in selNow) selNow - m.id else selNow + m.id)
                        } else {
                            val intent = Intent(Intent.ACTION_VIEW)
                                .setDataAndType(m.uri, if (m.isVideo) "video/*" else "image/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try { ctx.startActivity(intent) } catch (e: Exception) { }
                        }
                    }
                })
            }
            .pointerInput(Unit) {
                var anchor = -1
                var adding = true
                var base: Set<Long> = emptySet()
                fun applyRange(i: Int) {
                    val lo = minOf(anchor, i); val hi = maxOf(anchor, i)
                    val ids = (lo..hi).filter { it < itemsNow.size }.map { itemsNow[it].id }
                    onSel(if (adding) base + ids else base - ids.toSet())
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { p ->
                        val i = indexAt(p)
                        if (i != null && i < itemsNow.size) {
                            anchor = i; base = selNow
                            adding = itemsNow[i].id !in base
                            applyRange(i)
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        if (change.position.y < 100f) state.dispatchRawDelta(-25f)
                        else if (change.position.y > size.height - 100f) state.dispatchRawDelta(25f)
                        val i = indexAt(change.position)
                        if (anchor >= 0 && i != null) applyRange(i)
                    },
                    onDragEnd = { anchor = -1 },
                    onDragCancel = { anchor = -1 }
                )
            }
    ) {
        items(items, key = { it.id }) { m ->
            val sel = m.id in selected
            Box(Modifier.aspectRatio(1f)) {
                AsyncImage(
                    model = m.uri, imageLoader = loader, contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().padding(if (sel) 8.dp else 0.dp)
                )
                if (m.isVideo) Icon(Icons.Default.PlayArrow, null, tint = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(20.dp))
                if (sel) {
                    Box(Modifier.matchParentSize().background(Color(0x332196F3)))
                    Icon(Icons.Default.Check, null, tint = Color.White,
                        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp)
                            .clip(CircleShape).background(Color(0xFF2196F3)))
                }
            }
        }
    }
}

@Composable
fun Field(label: String, value: String, kb: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = kb), modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun RenameScreen(sel: List<Media>, all: List<Media>, busy: Boolean, onBack: () -> Unit, onApply: (List<PlanRow>) -> Unit) {
    var o by remember { mutableStateOf(Opts()) }
    var startTxt by remember { mutableStateOf("1") }
    var digitsTxt by remember { mutableStateOf("3") }
    val eff = o.copy(start = startTxt.toIntOrNull() ?: 1, digits = (digitsTxt.toIntOrNull() ?: 3).coerceIn(1, 8))
    val plan = remember(sel, all, eff) { buildPlan(sel, all, eff) }
    val changed = plan.count { it.newName != it.item.name }
    val errors = plan.count { it.error != null }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.Close, null) }
            Text("Rename ${sel.size} files", fontSize = 20.sp, modifier = Modifier.weight(1f))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("New name (blank = keep old name)", o.baseName) { o = o.copy(baseName = it) }
                    Field("Prefix (agey add)", o.prefix) { o = o.copy(prefix = it) }
                    Field("Suffix (naam er pore, extension er age)", o.suffix) { o = o.copy(suffix = it) }
                    Field("Find", o.find) { o = o.copy(find = it) }
                    Field("Replace with", o.replace) { o = o.copy(replace = it) }
                    Field("New extension (e.g. png, blank = keep)", o.ext) { o = o.copy(ext = it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Case:")
                        FilterChip(o.case == 0, { o = o.copy(case = 0) }, { Text("Keep") })
                        FilterChip(o.case == 1, { o = o.copy(case = 1) }, { Text("UPPER") })
                        FilterChip(o.case == 2, { o = o.copy(case = 2) }, { Text("lower") })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Add number _001", modifier = Modifier.weight(1f))
                        Switch(checked = o.numbering, onCheckedChange = { o = o.copy(numbering = it) })
                    }
                    if (o.numbering) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { Field("Start", startTxt, KeyboardType.Number) { startTxt = it } }
                        Box(Modifier.weight(1f)) { Field("Digits", digitsTxt, KeyboardType.Number) { digitsTxt = it } }
                    }
                    Text("Preview ($changed change hobe)", fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
            items(plan, key = { it.item.id }) { r ->
                Column {
                    Text(r.item.name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("→ " + r.newName, color = if (r.error != null) Color(0xFFD32F2F) else MaterialTheme.colorScheme.onSurface)
                    if (r.error != null) Text(r.error, fontSize = 12.sp, color = Color(0xFFD32F2F))
                }
            }
        }
        Button(
            onClick = { onApply(plan) }, enabled = !busy && errors == 0 && changed > 0,
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        ) { Text(if (busy) "Renaming..." else if (errors > 0) "$errors error ache" else "Rename $changed files") }
    }
}
