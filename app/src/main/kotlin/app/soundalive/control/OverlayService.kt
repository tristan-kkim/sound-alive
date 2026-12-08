package app.soundalive.control

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import app.soundalive.AppSettings
import app.soundalive.MainActivity
import app.soundalive.haptics.VibratorReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 다른 앱(게임) 위에 떠 있는 작은 켜기/끄기 버튼.
 *
 * - 누르면 진동만 켜고 끈다. 캡처(화면 공유 동의가 필요한 부분)는 그대로 두므로 다시 켤 때 동의를 또 받지 않는다.
 * - 끌어서 옮길 수 있고, 마지막 위치를 기억한다.
 * - 길게 누르면 앱을 연다.
 * - "다른 앱 위에 표시" 권한이 있어야 하고, 앱의 설정에서 표시 여부를 고른다.
 */
class OverlayService : Service() {
    private var view: TextView? = null
    private var scope: CoroutineScope? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppSettings.init(this)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        addButton()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { sc ->
            sc.launch {
                AppSettings.state.collectLatest { s ->
                    if (!s.overlay) {
                        stopSelf()
                        return@collectLatest
                    }
                    render(s.enabled)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addButton() {
        val wm = getSystemService(WindowManager::class.java)
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val size = dp(56f)
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", dp(8f))
            y = prefs.getInt("y", dp(160f))
        }
        val tv = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            alpha = 0.85f
            contentDescription = "sound-alive 진동 켜기/끄기"
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var dragging = false
        var downAt = 0L
        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    dragging = false; downAt = e.eventTime
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
                    } else if (e.eventTime - downAt > ViewConfiguration.getLongPressTimeout()) {
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } else {
                        toggle(this)
                    }
                    true
                }
                else -> false
            }
        }
        wm.addView(tv, lp)
        view = tv
    }

    private fun render(enabled: Boolean) {
        val tv = view ?: return
        tv.text = if (enabled) "진동\n켬" else "진동\n끔"
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (enabled) 0xFF3F51B5.toInt() else 0xFF616161.toInt())
            setStroke(dp(2f), 0xCCFFFFFF.toInt())
        }
    }

    override fun onDestroy() {
        scope?.cancel()
        view?.let { v -> runCatching { getSystemService(WindowManager::class.java).removeView(v) } }
        view = null
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "overlay"

        /** 진동만 켜고 끈다. 끌 때는 울리고 있는 진동도 바로 멈춘다. 캡처는 유지한다. */
        fun toggle(context: Context) {
            AppSettings.init(context)
            val on = !AppSettings.current.enabled
            AppSettings.update { it.copy(enabled = on) }
            if (!on) VibratorReport.vibrator(context).cancel()
        }

        fun sync(context: Context) {
            AppSettings.init(context)
            val want = AppSettings.current.overlay && Settings.canDrawOverlays(context)
            val i = Intent(context, OverlayService::class.java)
            if (want) runCatching { context.startService(i) } else context.stopService(i)
        }
    }
}
