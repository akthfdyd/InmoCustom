package kr.kro.evey.inmocustom

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 연결 유지용 포그라운드 서비스. 블루투스 이벤트를 받아 [GlassController.kick] 한다. */
class GlassService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON)
                        GlassController.kick("블루투스 켜짐", interrupt = true)
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    @Suppress("DEPRECATION")
                    val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (d?.address != null && d.address == Prefs.address(c))
                        GlassController.kick("글래스 ACL 연결", interrupt = true)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        GlassController.init(this)
        createChannel()
        val n = buildNotification(GlassController.state.value)
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTI_ID, n)

        val f = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        }
        ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_EXPORTED)

        CalendarPush.start(this)
        LiveBridge.listen(this)
        scope.launch {
            GlassController.state.collectLatest { st ->
                getSystemService(NotificationManager::class.java).notify(NOTI_ID, buildNotification(st))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MIC -> { useMic(intent.getBooleanExtra("on", false)); return START_STICKY }
            ACTION_DISCONNECT -> { GlassController.disconnect(); stopSelf(); return START_NOT_STICKY }
            ACTION_CONNECT -> GlassController.connect()
            else -> if (Prefs.wanted(this)) {
                if (GlassController.state.value.status == Status.OFF) GlassController.connect()
                else GlassController.kick("서비스 재시작")
            }
        }
        return START_STICKY
    }

    /** 통역에서 폰 마이크를 쓰는 동안 화면이 꺼져도 녹음되게 서비스 유형을 올린다. 앱이 화면에 있을 때만 올릴 수 있다. */
    private fun useMic(on: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        val n = buildNotification(GlassController.state.value)
        val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val type = if (on) device or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else device
        runCatching { startForeground(NOTI_ID, n, type) }
            .onFailure { android.util.Log.w("Live", "mic service: $it") }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        CalendarPush.stop(this)
        LiveBridge.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, Lang.s(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(st: GlassState): Notification {
        val text = when (st.status) {
            Status.OFF -> Lang.s(R.string.status_off)
            Status.CONNECTING -> st.detail?.text() ?: Lang.s(R.string.status_connecting)
            Status.CONNECTED -> Lang.s(R.string.status_connected) + (st.battery?.let { Lang.s(R.string.battery_suffix, it) } ?: "")
            Status.WAITING -> st.detail?.text() ?: Lang.s(R.string.status_waiting)
            Status.GAVE_UP -> st.detail?.text() ?: Lang.s(R.string.status_gave_up)
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, GlassService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("INMO Air")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, Lang.s(R.string.notif_disconnect), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL = "glass_status"
        const val NOTI_ID = 1
        private const val ACTION_MIC = "kr.kro.evey.inmocustom.MIC"
        fun micIntent(ctx: Context, on: Boolean): Intent =
            Intent(ctx, GlassService::class.java).setAction(ACTION_MIC).putExtra("on", on)
        const val ACTION_CONNECT = "kr.kro.evey.inmocustom.CONNECT"
        const val ACTION_DISCONNECT = "kr.kro.evey.inmocustom.DISCONNECT"

        /** 서비스 보장(복구용). 이미 연결돼 있으면 건드리지 않는다. */
        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, GlassService::class.java))
    }
}
