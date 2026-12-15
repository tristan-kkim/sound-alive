package app.soundalive.haptics

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationEffect
import app.soundalive.core.MotionStats
import kotlinx.coroutines.delay

/**
 * 진동을 내면서 폰의 가속도계로 실제 흔들림을 잰다(0.4.2).
 * 손 감각이 아니라 숫자로 "넣은 진폭이 모터 출력에 반영되는지"를 본다.
 * 가속도계가 없거나 권한이 없으면 null을 돌려준다(앱은 죽지 않는다).
 */
class VibrationMeter(context: Context) {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val available: Boolean get() = sensor != null

    /** 한 단계: [play]가 진동을 내고 오류 문장(없으면 null)을 돌려준다. [windowMs] 동안 잰다 */
    class Item(val group: String, val label: String, val windowMs: Long, val play: () -> String?)

    data class Row(val group: String, val label: String, val rms: Float, val net: Float, val samples: Int, val error: String?)

    data class Result(val sensorName: String, val rateHz: Float, val baseline: Float, val rows: List<Row>) {
        fun group(g: String) = rows.filter { it.group == g }

        /** 같은 묶음의 첫 단계(가장 약함)와 마지막 단계(가장 강함)로 판단 */
        fun verdict(g: String, nominalRatio: Float, from: Int = 0): MotionStats.Verdict? {
            val r = group(g).drop(from).filter { it.error == null }
            if (r.size < 2) return null
            return MotionStats.verdict(r.first().net, r.last().net, baseline, nominalRatio)
        }

        fun toText(): String = buildString {
            appendLine("실제 진동 측정(가속도계 ${sensorName}, %.0f Hz, 바탕 %.3f m/s²)".format(rateHz, baseline))
            rows.groupBy { it.group }.forEach { (g, list) ->
                val max = list.maxOf { it.net }.takeIf { it > 0f } ?: 1f
                appendLine("  [$g]")
                list.forEach {
                    appendLine("    %s: %.3f (최대 대비 %d%%, 표본 %d개)%s".format(it.label, it.net, (it.net / max * 100).toInt(), it.samples, it.error?.let { e -> " 오류 $e" } ?: ""))
                }
            }
        }
    }

    private class Sample(val tNs: Long, val x: Float, val y: Float, val z: Float)

    suspend fun measure(items: List<Item>, restMs: Long = 500, onProgress: (String) -> Unit = {}): Result? {
        val s = sensor ?: return null
        val samples = ArrayList<Sample>(20000)
        val thread = HandlerThread("vibration-meter").apply { start() }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                synchronized(samples) { samples.add(Sample(e.timestamp, e.values[0], e.values[1], e.values[2])) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        // 가능한 가장 빠른 주기(0µs). Android 12+는 HIGH_SAMPLING_RATE_SENSORS 권한이 있어야 200Hz를 넘는다.
        val ok = runCatching { sm!!.registerListener(listener, s, 0, Handler(thread.looper)) }.getOrDefault(false)
        if (!ok) { thread.quitSafely(); return null }
        try {
            delay(400)
            onProgress("바탕 흔들림 재는 중")
            val b0 = SystemClock.elapsedRealtimeNanos(); delay(600); val b1 = SystemClock.elapsedRealtimeNanos()
            val windows = ArrayList<Triple<Item, LongRange, String?>>()
            items.forEachIndexed { i, item ->
                onProgress("${i + 1}/${items.size} ${item.group} ${item.label}")
                val t0 = SystemClock.elapsedRealtimeNanos()
                val err = item.play()
                delay(item.windowMs)
                val t1 = SystemClock.elapsedRealtimeNanos()
                windows += Triple(item, (t0 + 15_000_000)..t1, err)
                delay(restMs)
            }
            val all = synchronized(samples) { ArrayList(samples) }
            fun rmsIn(r: LongRange): Pair<Float, Int> {
                val inside = all.filter { it.tNs in r }
                val arr = FloatArray(inside.size * 3)
                inside.forEachIndexed { i, p -> arr[3 * i] = p.x; arr[3 * i + 1] = p.y; arr[3 * i + 2] = p.z }
                return MotionStats.rms(arr, inside.size) to inside.size
            }
            val baseline = rmsIn(b0..b1).first
            val span = (all.lastOrNull()?.tNs ?: 0L) - (all.firstOrNull()?.tNs ?: 0L)
            val rate = if (span > 0) (all.size - 1) * 1e9f / span else 0f
            val rows = windows.map { (item, r, err) ->
                val (rms, n) = rmsIn(r)
                Row(item.group, item.label, rms, MotionStats.aboveBaseline(rms, baseline), n, err)
            }
            return Result(s.name ?: "?", rate, baseline, rows)
        } finally {
            sm?.unregisterListener(listener)
            thread.quitSafely()
        }
    }

    companion object {
        fun oneShot(amp: Int, ms: Long): VibrationEffect = VibrationEffect.createOneShot(ms, amp.coerceIn(1, 255))
    }
}
