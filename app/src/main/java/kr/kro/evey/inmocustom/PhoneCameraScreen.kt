package kr.kro.evey.inmocustom

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** 폰 카메라 화면의 상태. 회전해도 유지된다. */
class PhoneCameraModel : ViewModel() {
    var permitted by mutableStateOf(granted())
    var busy by mutableStateOf(false)

    val controller = LifecycleCameraController(Lang.app).apply {
        setEnabledUseCases(CameraController.IMAGE_CAPTURE)
    }

    fun granted() = Lang.app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** 찍어서 장축 768 JPEG 로 줄여 대화에 보낸다. */
    fun shoot(done: () -> Unit) {
        busy = true
        controller.takePicture(ContextCompat.getMainExecutor(Lang.app), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                viewModelScope.launch {
                    val jpeg = withContext(Dispatchers.Default) { runCatching { image.use(::shrink) }.getOrNull() }
                    busy = false
                    val ok = jpeg != null && LiveBridge.sendPhonePhoto(jpeg)
                    Toast.makeText(Lang.app, Lang.s(if (ok) R.string.phone_photo_sent else R.string.live_photo_failed),
                        Toast.LENGTH_SHORT).show()
                    if (ok) done()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                busy = false
                Toast.makeText(Lang.app, Lang.s(R.string.live_photo_failed), Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun shrink(image: ImageProxy): ByteArray {
        val source = image.toBitmap()
        val scale = minOf(1f, LONG_EDGE / maxOf(source.width, source.height))
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(image.imageInfo.rotationDegrees.toFloat())
        }
        val small = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private companion object {
        /** Gemini Live 영상 입력의 권장 크기(글래스 사진과 같다). */
        const val LONG_EDGE = 768f
    }
}

/** 접사처럼 글래스 카메라로 부족할 때 폰으로 찍어 보낸다. 화면을 누르면 초점, 두 손가락으로 확대. */
@Composable
fun PhoneCameraScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val model: PhoneCameraModel = viewModel()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.permitted = it }
    LaunchedEffect(Unit) {
        model.permitted = model.granted()
        if (!model.permitted) permission.launch(Manifest.permission.CAMERA)
    }
    DisposableEffect(owner, model.permitted) {
        if (model.permitted) model.controller.bindToLifecycle(owner)
        onDispose { model.controller.unbind() }
    }
    // 대화가 끝나면 보낼 곳이 없으므로 닫는다.
    val live = LiveBridge.active && LiveBridge.mode == LiveMode.TALK
    LaunchedEffect(live) { if (!live) onBack() }

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (model.permitted) AndroidView(
                factory = {
                    PreviewView(context).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER // 보이는 그대로 보낸다
                        controller = model.controller
                    }
                },
                modifier = Modifier.fillMaxSize(),
            ) else Text(stringResource(R.string.camera_permission), Modifier.padding(20.dp), color = Color.White)
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Button(
                onClick = { model.shoot(onBack) }, enabled = model.permitted && !model.busy,
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(if (model.busy) R.string.live_photo_sending else R.string.phone_photo_shoot)) }
        }
    }
}
