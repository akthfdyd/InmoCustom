package kr.kro.evey.inmocustom

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 내비 실험: 코드를 하나씩 보내고 매번 글래스 스크린샷을 받아 navicap/code_N.png 로 저장한다. */
object NaviCapture {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile var status: String = ""

    fun running() = job?.isActive == true

    fun start(from: Int, to: Int, dist: Int = 150) {
        if (running()) return
        job = scope.launch {
            GlassController.sendRaw(Protocol.navi(0, "테스트로", "현재도로", dist, 12345, 1800, state = "StartNavigation", mapType = 4))
            delay(1500)
            for (c in from..to) {
                status = "캡처 중: $c / $to"
                GlassController.sendRaw(Protocol.navi(c, "테스트로", "현재도로", dist, 12345, 1800))
                delay(1500)                       // 글래스가 그릴 시간
                GlassController.captureName = "code_%02d".format(c)
                GlassController.requestScreenshot()
                var w = 0
                while (GlassController.captureName != null && w < 40) { delay(250); w++ } // 최대 10초 대기
                if (GlassController.captureName != null) { GlassController.captureName = null; GlassController.log("내비 캡처 실패: $c") }
            }
            status = "캡처 완료 ($from~$to)"
            GlassController.log("내비 캡처 완료")
        }
    }

    fun stop() { job?.cancel(); GlassController.captureName = null; status = "중단됨" }
}
