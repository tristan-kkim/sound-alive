package app.soundalive.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

/**
 * 엔진 층(0.4.0): 엔진·배기음이 게임용(효과음 위주)에서도 남고, 가속하면 세지고, 폭발마다의 떨림이 보이는지.
 * 매끈한 배경음악은 여전히 걸러야 한다. 수치는 app/build/reports/haptics/engine.md에 남긴다.
 */
class EngineRumbleTest {
    private val sr = 48_000

    private fun amps(sound: TestSound, s: HapticSettings) =
        HapticPipeline(sr, HapticMode.BANDS, s).processAll(sound.synthesize(sr)).map { it.frame.amplitude }

    private fun List<Float>.win(fromS: Double, toS: Double) = subList((fromS * 100).toInt(), (toS * 100).toInt())
    private fun List<Float>.mean() = average().toFloat()
    private fun List<Float>.cv(): Float {
        val m = mean(); if (m <= 0f) return 0f
        return (sqrt(map { (it - m) * (it - m) }.average()) / m).toFloat()
    }

    private val game = HapticSettings(effectsOnly = true)

    @Test
    fun engineSurvivesGameModeAndFollowsRevs() {
        val now = amps(TestSound.ENGINE_REV, game)
        val before = amps(TestSound.ENGINE_REV, game.copy(rumble = 0f))
        val idle = now.win(0.5, 1.0).mean()
        val rev = now.win(2.0, 3.0).mean()
        val burble = now.win(0.5, 1.5).cv()
        val music = amps(TestSound.MUSIC_AND_EFFECTS, game)
        val musicOnly = music.win(1.0, 1.9).max()
        val musicBefore = amps(TestSound.MUSIC_AND_EFFECTS, game.copy(rumble = 0f)).win(1.0, 1.9).max()
        val smoothAllowed = amps(TestSound.MUSIC_AND_EFFECTS, game.copy(rumble = 2f)).win(1.0, 1.9).mean()

        File("build/reports/haptics").mkdirs()
        File("build/reports/haptics/engine.md").writeText(
            """
            |# 엔진 층 측정(세기 상한 0.7, 게임용 = 효과음 위주)
            |
            || 항목 | 엔진 층 끔(0.3.0과 같음) | 엔진 층 켬(0.4.1, 체감 곡선) |
            ||---|---|---|
            || 엔진 가속 0.5~1.0초(공회전) 평균 세기 | %.2f | %.2f |
            || 엔진 가속 2.0~3.0초(고회전) 평균 세기 | %.2f | %.2f |
            || 공회전 떨림(변동계수) | %.2f | %.2f |
            || 음악+효과음 1.0~1.9초(음악만) 최대 세기 | %.3f | %.3f |
            |
            |감도 200%%(매끈한 저음도 통과)일 때 음악만 구간 평균 세기: %.2f
            """.trimMargin().format(
                before.win(0.5, 1.0).mean(), idle, before.win(2.0, 3.0).mean(), rev,
                before.win(0.5, 1.5).cv(), burble, musicBefore, musicOnly, smoothAllowed,
            )
        )

        // 예전 방식은 회전이 오르면(소리 무게가 150Hz 위로, 배경 거르기가 따라잡음) 진동이 사라졌다
        assertTrue("before=${before.win(2.0, 3.0).mean()}", before.win(2.0, 3.0).mean() < 0.05f)
        assertTrue("idle=$idle", idle > 0.2f)
        assertTrue("idle=$idle rev=$rev", rev > idle * 1.15f)
        // 체감 곡선(0.4.1)은 바닥값 위에서 dB를 고르게 펼쳐 비율(변동계수)은 작아진다. 세기 폭으로는 ±0.1 정도
        assertTrue("burble=$burble", burble > 0.18f)
        assertTrue("musicOnly=$musicOnly", musicOnly < 0.06f)
        assertTrue("smoothAllowed=$smoothAllowed", smoothAllowed > 0.1f)
    }

    @Test
    fun rumbleStaysUnderCapAndOffMeansOff() {
        for (snd in listOf(TestSound.ENGINE, TestSound.ENGINE_REV, TestSound.MIX)) {
            val a = amps(snd, HapticSettings(intensity = 0.4f, rumble = 2f, effectsOnly = false))
            assertTrue(a.all { it <= 0.4f + 1e-6f })
        }
        val off = amps(TestSound.ENGINE_REV, game.copy(rumble = 0f))
        val on = amps(TestSound.ENGINE_REV, game)
        assertTrue("off=${off.win(0.5, 4.0).sum()} on=${on.win(0.5, 4.0).sum()}", off.win(0.5, 4.0).sum() < on.win(0.5, 4.0).sum() * 0.2f)
    }
}
