package app.soundalive.core

/**
 * 캡처가 막혔는지 추정한다.
 *
 * 안드로이드는 캡처를 막은 앱의 소리를 오류 없이 무음(표본 0)으로 건넨다. 그래서 막힘은 직접 알 수 없고,
 * "다른 앱이 지금 소리를 내고 있다"(AudioManager의 재생 정보)는데 받은 신호가 일정 시간 완전한 0이면
 * "막혔거나 캡처할 수 없는 소리"로 추정한다.
 */
enum class CaptureStatus {
    /** 아직 판단할 만큼 받지 않았다. */
    STARTING,

    /** 신호가 들어온다. */
    RECEIVING,

    /** 신호가 없고, 다른 앱도 소리를 내지 않는다. */
    QUIET,

    /** 다른 앱이 소리를 내는데 신호가 계속 0이다: 그 앱이 캡처를 막았거나 캡처할 수 없는 용도의 소리. */
    LIKELY_BLOCKED,
}

/**
 * 시계 기준으로 판단한다. 소리를 내는 앱이 없을 때 캡처 쪽에는 표본이 아주 드문드문 오거나 아예 오지 않아서,
 * 받은 표본 수로 시간을 세면 판단이 끝없이 미뤄진다(에뮬레이터에서 확인).
 */
class CaptureHealth(private val silenceMs: Long = 2500) {
    private var startedAt = -1L
    private var lastSignalAt = -1L

    fun start(nowMs: Long) {
        startedAt = nowMs
        lastSignalAt = -1L
    }

    /** 받은 구간마다 부른다. */
    fun onFrame(nowMs: Long, peak: Float) {
        if (startedAt < 0) startedAt = nowMs
        if (peak > DIGITAL_SILENCE) lastSignalAt = nowMs
    }

    /**
     * @param otherPlaybackActive 다른 앱의 재생이 있는가(캡처 가능한 용도인지와 무관하게)
     */
    fun status(nowMs: Long, otherPlaybackActive: Boolean): CaptureStatus {
        if (startedAt < 0) return CaptureStatus.STARTING
        if (lastSignalAt >= 0 && nowMs - lastSignalAt < silenceMs) return CaptureStatus.RECEIVING
        if (nowMs - startedAt < silenceMs) return CaptureStatus.STARTING
        return if (otherPlaybackActive) CaptureStatus.LIKELY_BLOCKED else CaptureStatus.QUIET
    }

    companion object {
        /** 16비트 PCM 한 단계(1/32768)보다 작으면 완전한 무음으로 본다. */
        const val DIGITAL_SILENCE = 1f / 32768f
    }
}
