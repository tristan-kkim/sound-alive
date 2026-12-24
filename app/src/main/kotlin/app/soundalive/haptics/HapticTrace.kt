package app.soundalive.haptics

import app.soundalive.core.FrameFeatures
import app.soundalive.core.VibrationCommand

/**
 * 최근 약 10초의 "소리 대역 크기 → 변환 세기 → Vibrator에 넘긴 명령"을 기록한다.
 * 진동이 일률적인지 기기에서 확인할 때 CSV로 공유한다(캡처 화면 → 기록 공유).
 */
object HapticTrace {
    private const val CAP = 1000
    private val rows = ArrayDeque<String>(CAP)
    private var t0 = -1L

    @Synchronized
    fun frame(nowMs: Long, f: FrameFeatures, amplitude: Float, command: String) {
        if (t0 < 0) t0 = nowMs
        if (rows.size >= CAP) rows.removeFirst()
        rows.addLast(
            "%d,%.1f,%.1f,%.1f,%.1f,%.2f,%.2f,%.2f,%.0f,%.2f,%.3f,%s".format(
                nowMs - t0, f.bassDb, f.lowMidDb, f.midDb, f.highDb, f.bassOnset, maxOf(f.lowMidOnset, f.midOnset), f.highOnset, f.f0Hz, f.tonality, amplitude, command,
            ),
        )
    }

    @Synchronized
    fun clear() { rows.clear(); t0 = -1 }

    @Synchronized
    fun csv(): String = buildString {
        appendLine("ms,bass_db,lowmid_db,mid_db,high_db,bass_onset,mid_onset,high_onset,f0_hz,tonality,amplitude,command")
        rows.forEach { appendLine(it) }
    }

    /** Vibrator에 넘긴 명령을 한 칸 문자열로(쉼표 없이) */
    fun describe(c: VibrationCommand?): String = when (c) {
        null -> ""
        is VibrationCommand.Waveform -> "wave " + c.amplitudes.joinToString(" ") + " / " + c.timingsMs.joinToString(" ") + "ms"
        is VibrationCommand.Primitive -> "%s %.2f".format(c.kind.label, c.scale)
        is VibrationCommand.Composition -> c.parts.joinToString("+") { "%s %.2f".format(it.kind.label, it.scale) }
        is VibrationCommand.Pulse -> "pulse ${c.durationMs}ms"
        is VibrationCommand.Envelope -> "envelope ${c.points.size}pt"
        is VibrationCommand.Frequency -> "freq ${c.points.size}pt"
        VibrationCommand.Stop -> "stop"
    }
}
