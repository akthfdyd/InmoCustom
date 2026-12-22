package kr.kro.evey.inmocustom

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val SHOT_INTERVAL_MS = 10_000L
private const val TOUCH_QUIET_MS = 3_000L

// HID 키 사용 코드
private const val K_ENTER = 0x28
private const val K_ESC = 0x29
private const val K_BACKSPACE = 0x2A
private const val K_TAB = 0x2B
private const val K_RIGHT = 0x4F
private const val K_LEFT = 0x50
private const val K_DOWN = 0x51
private const val K_UP = 0x52

@Composable
fun RemoteScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val hid by HidRemote.state.collectAsStateWithLifecycle()
    val glass by GlassController.state.collectAsStateWithLifecycle()
    val shot by GlassController.lastShot.collectAsStateWithLifecycle()
    val cursor by HidRemote.cursor.collectAsStateWithLifecycle()
    var jump by remember { mutableStateOf(false) }      // 탭한 곳으로 이동 모드
    var auto by remember { mutableStateOf(true) }       // 10초마다 화면 갱신
    var text by remember { mutableStateOf("") }
    var sens by remember { mutableStateOf(1.0f) }
    var touching by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableStateOf(0L) }

    BackHandler { onBack() }

    // HID 등록 → 글래스에 연결
    LaunchedEffect(hid.registered) {
        if (!hid.registered) HidRemote.start(ctx)
        else if (!hid.connected) HidRemote.connect(ctx)
    }
    // 화면이 열려 있는 동안 10초마다 스크린샷(저장하지 않고 배경으로만)
    val glassUp = glass.status == Status.CONNECTED
    // 화면이 실제로 보일 때(RESUMED)만 동작: 홈/다른 앱으로 나가면 갱신과 remoteMode 모두 해제
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifeState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val visible = lifeState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    DisposableEffect(visible) {
        GlassController.remoteMode = visible
        onDispose { GlassController.remoteMode = false }
    }
    LaunchedEffect(glassUp, auto, visible) {
        if (!glassUp || !visible) return@LaunchedEffect
        GlassController.requestScreenshot() // 열 때/돌아올 때 한 번
        while (auto) {
            delay(SHOT_INTERVAL_MS)
            // 터치 중이거나 마지막 터치 후 3초 이내면 마우스 지연을 피하려고 건너뜀
            while (touching || System.currentTimeMillis() - lastTouch < TOUCH_QUIET_MS) delay(500)
            GlassController.requestScreenshot()
        }
    }

    val bitmap = remember(shot) { shot?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text(
            stringResource(R.string.remote_status, hid.detail.text(), stringResource(if (glassUp) R.string.glass_up else R.string.glass_down)) + (glass.shotStatus?.let { "\n" + it.text() } ?: ""),
            style = MaterialTheme.typography.bodySmall
        )

        // 끌기=상대 이동, 탭=클릭, 길게=오른쪽 클릭.
        // [원래 동작] 끌기=커서 이동, 탭=클릭, 길게=오른쪽 클릭
        // [추가] 두 손가락: 대고 바로 뗌=오른쪽 클릭, 대고 끌기=드래그(왼쪽 버튼 누른 채 이동).
        //   두 손가락 감지는 Initial 패스에서 먼저 보고, 두 손가락이 되면 이벤트를 소비해 아래의 한 손가락 처리가 끼어들지 못하게 한다.
        val gesture = Modifier
            .pointerInput(Unit) { // 터치 여부만 관찰(소비하지 않음)
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        touching = ev.changes.any { it.pressed }
                        lastTouch = System.currentTimeMillis()
                    }
                }
            }
            .pointerInput(sens) {
                awaitEachGesture {
                    val slop = viewConfiguration.touchSlop
                    val k = HidRemote.SCREEN_W.toFloat() / size.width * sens
                    fun centroid(ps: List<PointerInputChange>): Offset {
                        val t = ps.take(2)
                        return Offset(t.map { it.position.x }.average().toFloat(), t.map { it.position.y }.average().toFloat())
                    }
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var two = false; var dragging = false; var cTotal = Offset.Zero; var prev = Offset.Zero
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = ev.changes.filter { it.pressed }
                        if (!two) {
                            if (pressed.isEmpty()) break          // 한 손가락만 쓰고 끝남: 아래 처리에 맡김
                            if (pressed.size < 2) continue
                            two = true; prev = centroid(pressed)
                            ev.changes.forEach { it.consume() }
                            continue
                        }
                        ev.changes.forEach { it.consume() }
                        if (pressed.size < 2) {                    // 한 손가락이라도 떼면 종료
                            if (dragging) HidRemote.buttons(0) else HidRemote.click(2)
                            var rest = pressed.isNotEmpty()
                            while (rest) {                          // 남은 손가락이 다 떨어질 때까지 소비
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                e.changes.forEach { it.consume() }
                                rest = e.changes.any { it.pressed }
                            }
                            break
                        }
                        val cen = centroid(pressed); val d = cen - prev; prev = cen
                        if (!dragging) {
                            cTotal += d
                            if (cTotal.getDistance() > slop) { dragging = true; HidRemote.buttons(1) }
                        } else HidRemote.move((d.x * k).roundToInt(), (d.y * k).roundToInt(), buttons = 1)
                    }
                }
            }
            .pointerInput(jump) {
                detectTapGestures(
                    onTap = { p ->
                        if (jump) HidRemote.moveTo(p.x / size.width * HidRemote.SCREEN_W, p.y / size.height * HidRemote.SCREEN_H)
                        HidRemote.click(1)
                    },
                    onLongPress = { HidRemote.click(2) },
                )
            }
            .pointerInput(jump) {
                if (!jump) detectDragGestures { change, drag ->
                    change.consume()
                    val k = HidRemote.SCREEN_W.toFloat() / size.width
                    HidRemote.move((drag.x * k * sens).roundToInt(), (drag.y * k * sens).roundToInt())
                }
            }

        // 터치패드: 스크린샷 배경 위에서 조작
        Box(
            Modifier.fillMaxWidth().aspectRatio(HidRemote.SCREEN_W.toFloat() / HidRemote.SCREEN_H)
                .background(Color(0xFF202020)).border(1.dp, Color.Gray)
                .then(gesture),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            else Text(stringResource(R.string.waiting_shot), color = Color.LightGray)
            Canvas(Modifier.fillMaxSize()) { // 추정 커서 위치(마우스 모드)
                val c = Offset(cursor.first / HidRemote.SCREEN_W * size.width, cursor.second / HidRemote.SCREEN_H * size.height)
                drawCircle(Color.Red, 9f, c, style = Stroke(3f))
                drawCircle(Color.Red, 2.5f, c)
            }
        }
        Text(stringResource(R.string.gesture_help), style = MaterialTheme.typography.bodySmall)

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = jump, onCheckedChange = { jump = it })
            Text(stringResource(R.string.jump_click))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = auto, onCheckedChange = { auto = it })
            Text(stringResource(R.string.auto_refresh))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.homeCursor() }) { Text(stringResource(R.string.home_point)) }
            OutlinedButton(enabled = glassUp, onClick = { GlassController.requestScreenshot() }) { Text(stringResource(R.string.refresh_screen)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sensitivity, "%.1f".format(sens)))
            OutlinedButton(onClick = { sens = (sens - 0.2f).coerceAtLeast(0.4f) }) { Text("−") }
            OutlinedButton(onClick = { sens = (sens + 0.2f).coerceAtMost(3f) }) { Text("+") }
        }

        // 키보드
        OutlinedTextField(
            value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.text_label)) }, singleLine = true,
            supportingText = { if (text.any { !HidRemote.canType(it) }) Text(stringResource(R.string.skip_note)) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = hid.connected && text.isNotEmpty(), onClick = { HidRemote.typeText(text); text = "" }) { Text(stringResource(R.string.send)) }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_BACKSPACE) }) { Text("⌫") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_ESC) }) { Text("Esc", maxLines = 1, softWrap = false) }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_TAB) }) { Text("Tab", maxLines = 1, softWrap = false) }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_ENTER) }) { Text(stringResource(R.string.enter), maxLines = 1, softWrap = false) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_LEFT) }) { Text("←") }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_UP) }) { Text("↑") }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_DOWN) }) { Text("↓") }
            OutlinedButton(enabled = hid.connected, onClick = { HidRemote.key(K_RIGHT) }) { Text("→") }
        }
    }
}
