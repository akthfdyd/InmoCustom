package kr.kro.evey.inmocustom

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 한쪽(폰/글래스) 탐색 상태. 토글로 오가도 경로·선택·스크롤이 그대로 남는다. */
class SideState(val src: FsSource, initial: String) {
    var path by mutableStateOf(initial)
    var listing by mutableStateOf<FsListing?>(null)
    var error by mutableStateOf<Msg?>(null)
    var loading by mutableStateOf(false)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var reload by mutableIntStateOf(0)
    var loadedKey: String? = null
    val scroll = LazyListState()

    val atRoot get() = listing?.let { it.path == it.root } ?: true
    fun display(): String = listing?.let { it.path.removePrefix(it.root).ifEmpty { "/" } } ?: "/"
    fun child(name: String) = listing!!.path.trimEnd('/') + "/" + name
    fun up() { listing?.let { path = it.path.substringBeforeLast('/', it.root).ifEmpty { it.root } } }
    fun invalidate() { loadedKey = null; reload++ }
}

/** 메인 화면에서 "파일 관리"가 열려 있는지. 회전해도 유지된다. */
class FilesNav : ViewModel() {
    var open by mutableStateOf(false)
}

/**
 * 파일 관리 화면의 모든 상태. 회전으로 화면이 다시 만들어져도
 * 탐색 위치, 선택, 진행 중인 전송, 블루투스 연결이 끊기지 않는다.
 */
class FilesModel : ViewModel() {
    val phone = SideState(PhoneFs, PhoneFs.root)
    val glass = SideState(GlassFs, "")
    var glassSide by mutableStateOf(false)
    var permOk by mutableStateOf(false)
    var running by mutableStateOf(false)
    var prog by mutableStateOf(TransferProgress(0, 0, 0, 0, ""))
    var thumbTick by mutableIntStateOf(0) // 썸네일이 새로 도착할 때마다 올라가 화면을 다시 그리게 한다
    private var job: Job? = null

    val cur get() = if (glassSide) glass else phone
    val other get() = if (glassSide) phone else glass

    fun refreshPermission(ctx: Context) {
        val ok = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (ok != permOk) { permOk = ok; phone.invalidate() }
    }

    /** 현재 쪽의 현재 폴더 목록을 읽는다. 이미 읽은 폴더면 건너뛴다. */
    suspend fun load() {
        val s = cur
        if (!glassSide && !permOk) return
        val key = "${s.path}#${s.reload}"
        if (s.loadedKey == key) return
        s.loading = true; s.error = null
        s.src.list(s.path)
            .onSuccess { s.listing = it; s.loadedKey = key; s.scroll.scrollToItem(0) }
            .onFailure { e ->
                if (e is CancellationException) throw e
                s.error = (e as? FsError)?.m ?: msg(R.string.files_failed, e.message ?: "")
            }
        s.loading = false
    }

    suspend fun loadThumb(src: FsSource, key: String, path: String, e: FsEntry) {
        if (e.dir || !Thumbs.has(e.name) || key in Thumbs.none || Thumbs.cache.get(key) != null) return
        val b = src.thumb(path, e.mtime)
        if (b != null) { Thumbs.cache.put(key, b); thumbTick++ } else Thumbs.none.add(key)
    }

    fun cancel() { job?.cancel() }

    fun send() {
        val ctx = Lang.app
        val toPhone = glassSide
        val src = cur; val dst = other
        val items = src.selected.toList()
        val destDir = dst.listing?.path ?: if (toPhone) PhoneFs.root else ""
        prog = TransferProgress(0, 0, 0, 0, ""); running = true
        job = viewModelScope.launch {
            val r = if (toPhone) FsTransfer.toPhone(ctx, items, destDir) { prog = it }
                    else FsTransfer.toGlass(ctx, items, destDir) { prog = it }
            running = false
            dst.invalidate()
            r.onSuccess { n ->
                Toast.makeText(ctx, msg(R.string.files_done, n).text(), Toast.LENGTH_SHORT).show()
                src.selected = emptySet()
                glassSide = !toPhone // 목적지 탭으로 넘어가 결과를 바로 보여 준다
            }.onFailure { e ->
                if (e is CancellationException) return@onFailure
                android.util.Log.w("FsTransfer", "transfer failed", e)
                val m = (e as? FsError)?.m ?: msg(R.string.files_failed, e.message ?: e.javaClass.simpleName)
                Toast.makeText(ctx, m.text(), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCleared() { FsLink.close() }
}

@Composable
fun FilesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val m: FilesModel = viewModel()
    val cur = m.cur
    val other = m.other
    val glassSide = m.glassSide

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { m.refreshPermission(ctx) }

    // 화면을 떠날 때만 블루투스 연결을 닫는다(회전·전송 중에는 유지)
    DisposableEffect(Unit) {
        onDispose { if (!m.running && (ctx as? Activity)?.isChangingConfigurations != true) FsLink.close() }
    }
    LaunchedEffect(Unit) { while (true) { m.refreshPermission(ctx); kotlinx.coroutines.delay(1000) } }

    BackHandler(enabled = !m.running) { if (!cur.atRoot && cur.listing != null) cur.up() else onBack() }

    LaunchedEffect(glassSide, cur.path, cur.reload, m.permOk) { m.load() }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !m.running) { Text("←", style = MaterialTheme.typography.titleLarge) }
            Text(stringResource(R.string.files_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            SegmentedButton(selected = !glassSide, onClick = { m.glassSide = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                Text(stringResource(R.string.files_phone) + if (m.phone.selected.isNotEmpty()) " (${m.phone.selected.size})" else "")
            }
            SegmentedButton(selected = glassSide, onClick = { m.glassSide = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                Text(stringResource(R.string.files_glass) + if (m.glass.selected.isNotEmpty()) " (${m.glass.selected.size})" else "")
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { cur.up() }, enabled = !cur.atRoot && cur.listing != null) { Text("↑", style = MaterialTheme.typography.titleMedium) }
            Text(cur.display(), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider()

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val l = cur.listing
            when {
                !glassSide && !m.permOk -> PermissionCard {
                    if (Build.VERSION.SDK_INT >= 30)
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                    else permLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                cur.error != null -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(cur.error!!.text())
                    Button(onClick = { cur.invalidate() }) { Text(stringResource(R.string.files_retry)) }
                }
                l == null -> Text(if (cur.loading) "…" else "", Modifier.padding(20.dp))
                l.entries.isEmpty() -> Text(stringResource(R.string.files_empty), Modifier.padding(20.dp))
                else -> LazyColumn(Modifier.fillMaxSize(), state = cur.scroll) {
                    items(l.entries, key = { it.name }) { e ->
                        val p = cur.child(e.name)
                        FileRow(m, cur.src, if (glassSide) "g" else "p", p, e, p in cur.selected,
                            onToggle = { cur.selected = if (p in cur.selected) cur.selected - p else cur.selected + p },
                            onOpen = { cur.path = p })
                    }
                }
            }
        }

        Surface(tonalElevation = 3.dp) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.files_selected, cur.selected.size), Modifier.weight(1f))
                    if (cur.selected.isNotEmpty()) {
                        TextButton(onClick = { cur.selected = emptySet() }) { Text(stringResource(R.string.files_clear)) }
                        // 지금 보고 있는 폴더의 항목(파일·폴더)을 모두 더한다. 다른 폴더에서 고른 것은 그대로 둔다.
                        val here = cur.listing?.takeIf { cur.loadedKey == "${cur.path}#${cur.reload}" }?.entries.orEmpty().map { cur.child(it.name) }
                        TextButton(onClick = { cur.selected = cur.selected + here }, enabled = !cur.selected.containsAll(here)) {
                            Text(stringResource(R.string.files_select_all))
                        }
                    }
                }
                Button(
                    onClick = { m.send() },
                    enabled = cur.selected.isNotEmpty() && !m.running,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (glassSide) R.string.files_send_to_phone else R.string.files_send_to_glass)) }
                Text(stringResource(R.string.files_dest, other.display()), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (m.running) {
        val prog = m.prog
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.files_sending)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val f = if (prog.totalBytes > 0) prog.doneBytes.toFloat() / prog.totalBytes else 0f
                    LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.files_progress, prog.fileIdx, prog.fileCount))
                    Text(prog.current, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { m.cancel() }) { Text(stringResource(R.string.files_cancel)) } },
        )
    }
}

@Composable
private fun PermissionCard(onGrant: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.files_perm_needed))
            Button(onClick = onGrant) { Text(stringResource(R.string.files_perm_btn)) }
        }
    }
}

@Composable
private fun FileRow(m: FilesModel, src: FsSource, tag: String, path: String, e: FsEntry, checked: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val key = "$tag:$path:${e.mtime}"
    LaunchedEffect(key) { m.loadThumb(src, key, path, e) } // 화면에 보이는 동안만 요청된다
    Row(
        Modifier.fillMaxWidth().clickable { if (e.dir) onOpen() else onToggle() }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            m.thumbTick // 읽기만 해서 새 썸네일이 오면 다시 그린다
            val b = Thumbs.cache.get(key)
            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text(if (e.dir) "📁" else "📄", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(e.mtime))
            Text(
                (if (e.dir) stringResource(R.string.files_folder) else Formatter.formatShortFileSize(ctx, e.size)) + " · " + date,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}
