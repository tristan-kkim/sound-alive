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

class CaptureHealth(private val frameMs: Int = 10, private val silenceMs: Int = 2500) {
    private var silentMs = 0
    private var seenMs = 0

    /**
     * @param peak 이번 구간 표본 절댓값 최대
     * @param otherPlaybackActive 다른 앱의 재생이 있는가(캡처 가능한 용도인지와 무관하게)
     */
    fun update(peak: Float, otherPlaybackActive: Boolean): CaptureStatus {
        seenMs += frameMs
        if (peak > DIGITAL_SILENCE) {
            silentMs = 0
            return CaptureStatus.RECEIVING
        }
        silentMs += frameMs
        if (seenMs < silenceMs) return CaptureStatus.STARTING
        if (silentMs < silenceMs) return CaptureStatus.RECEIVING
        return if (otherPlaybackActive) CaptureStatus.LIKELY_BLOCKED else CaptureStatus.QUIET
    }

    fun reset() {
        silentMs = 0
        seenMs = 0
    }

    companion object {
        /** 16비트 PCM 한 단계(1/32768)보다 작으면 완전한 무음으로 본다. */
        const val DIGITAL_SILENCE = 1f / 32768f
    }
}
