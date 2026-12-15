package app.soundalive.capture

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import app.soundalive.AppSettings
import app.soundalive.MainActivity
import app.soundalive.R
import app.soundalive.core.CaptureHealth
import app.soundalive.core.CaptureStatus
import app.soundalive.core.HapticPipeline
import app.soundalive.core.VibrationCommand
import app.soundalive.haptics.DisplayInfo
import app.soundalive.haptics.HapticOutput
import app.soundalive.haptics.HapticTrace
import app.soundalive.haptics.VibratorReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 화면이 보는 캡처 상태. 화면은 접기/펼치기 때 다시 만들어지지만 이 값은 서비스와 함께 남는다. */
data class CaptureUiState(
    val running: Boolean = false,
    val status: CaptureStatus = CaptureStatus.STARTING,
    val level: Float = 0f,
    val bass: Float = 0f,
    val amplitude: Float = 0f,
    val sampleRate: Int = 0,
    val bufferMs: Float = 0f,
    /** 10ms 구간 하나를 분석·명령하는 데 걸린 시간(평균, ms) */
    val processMs: Float = 0f,
    val commandsPerSec: Float = 0f,
    /** AudioManager가 알려 주는 지금 재생 중인 소리의 용도들 */
    val activeUsages: List<String> = emptyList(),
    val mode: String = "",
    /** 실제로 받는 채널 수와, 더 많은 채널을 열어 본 결과 */
    val channels: Int = 0,
    val channelProbe: String = "",
    val pitch: Float = 0f,
    /** 음높이로 구분(0.4.4): 추정한 음높이(Hz, 없으면 0), 뚜렷함, 지금 펄스 간격(ms, 무음이면 0) */
    val pitchHz: Float = 0f,
    val tonality: Float = 0f,
    val pitchPeriodMs: Float = 0f,
    val pan: Float = 0f,
    val width: Float = 0f,
    val foreground: Float = 0f,
    /** EQ 미터: 대역별 크기(0..1, -60~-6dBFS) */
    val bandBass: Float = 0f,
    val bandLowMid: Float = 0f,
    val bandMid: Float = 0f,
    val bandHigh: Float = 0f,
    /** 지금 나가는 진동: 종류(세기 파형, THUD, CLICK, TICK, 기기 엔진 …)와 세기 */
    val outputKind: String = "",
    val outputLevel: Float = 0f,
    /** 최근 primitive 기록(최대 12개, 새 것이 앞) */
    val recentHits: List<String> = emptyList(),
    /** 엔진 층이 지금 소리를 거친 소리(엔진·배기음)로 보는 정도(0..1). 대역 분담 방식에서만 */
    val engineLike: Float = 0f,
    /** 화면 꺼짐·켜짐·잠금 기록(새 것이 앞, 최대 8개). 화면이 꺼진 동안에도 캡처·진동이 이어졌는지 본다 */
    val screenLog: List<String> = emptyList(),
    /** 기기 햅틱 엔진 방식이 켜졌는지, 못 켰으면 이유 */
    val engineActive: Boolean = false,
    val engineNote: String? = null,
    val error: String? = null,
    val stoppedReason: String? = null,
)

object CaptureState {
    internal val mutable = MutableStateFlow(CaptureUiState())
    val state: StateFlow<CaptureUiState> = mutable.asStateFlow()
}

/**
 * 다른 앱이 재생하는 소리를 MediaProjection + AudioPlaybackCapture로 받아 진동으로 바꾸는 포그라운드 서비스.
 *
 * 순서(Android 14+ 요구 사항): 화면에서 사용자 동의를 받는다 → 이 서비스를 mediaProjection 유형으로
 * startForeground → 그 뒤에 getMediaProjection. 화면 없이 소리만 받으므로 VirtualDisplay는 만들지 않는다.
 */
class CaptureService : Service() {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var projection: MediaProjection? = null
    @Volatile private var record: AudioRecord? = null

    // 감시용: 캡처 스레드는 소리가 없으면 read()에서 멈춰 있을 수 있으므로, 상태 판단 일부는 메인 스레드 타이머가 한다.
    private val health = CaptureHealth()
    @Volatile private var otherPlaying = false
    @Volatile private var usages: List<String> = emptyList()
    @Volatile private var cmdTotal = 0L
    @Volatile private var engineOn = false
    private var watchTicks = 0

    // 화면 꺼짐 동안의 동작 기록. 캡처 스레드가 세고 메인 스레드가 읽는다.
    @Volatile private var screenOffAt = -1L
    @Volatile private var framesWhileOff = 0L
    @Volatile private var cmdsWhileOff = 0L
    @Volatile private var wasLocked = false
    private val screenLog = ArrayDeque<String>()
    private fun logScreen(text: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date())
        val line = "$stamp $text"
        Log.i(TAG, "screen: $line")
        screenLog.addFirst(line)
        while (screenLog.size > 8) screenLog.removeLast()
        CaptureState.mutable.value = CaptureState.mutable.value.copy(screenLog = screenLog.toList())
    }
    private fun locked() = runCatching { getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked }.getOrDefault(false)
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    framesWhileOff = 0; cmdsWhileOff = 0
                    screenOffAt = SystemClock.elapsedRealtime()
                    logScreen("화면 꺼짐(잠금 ${if (locked()) "됨" else "아직 안 됨"}), 캡처 계속")
                }
                Intent.ACTION_SCREEN_ON -> {
                    val off = screenOffAt
                    screenOffAt = -1
                    if (off >= 0) {
                        val sec = (SystemClock.elapsedRealtime() - off) / 1000.0
                        logScreen("화면 켜짐: 꺼진 %.0f초 동안 소리 구간 %d개 받음, 진동 명령 %d개 보냄".format(sec, framesWhileOff, cmdsWhileOff))
                    } else logScreen("화면 켜짐")
                }
                Intent.ACTION_USER_PRESENT -> logScreen("잠금 풀림")
            }
        }
    }
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val audio = getSystemService(AudioManager::class.java)
            val configs = runCatching { audio.activePlaybackConfigurations }.getOrDefault(emptyList())
            // 기기 햅틱 엔진 방식이 다시 내보내는 이 앱의 소리는 "다른 앱 소리"로 세지 않는다.
            val others = if (engineOn) configs.filterNot { DeviceHapticEngine.isOwnTrack(it.audioAttributes) } else configs
            usages = others.map { usageName(it.audioAttributes.usage) }.distinct()
            otherPlaying = others.isNotEmpty()
            val now = SystemClock.elapsedRealtime()
            val cur = CaptureState.mutable.value
            val status = synchronized(health) { health.status(now, otherPlaying) }
            CaptureState.mutable.value = if (status == CaptureStatus.RECEIVING) {
                cur.copy(status = status, activeUsages = usages)
            } else {
                // 소리를 내는 앱이 없으면 캡처 쪽에 표본이 거의 오지 않아 화면 값이 갱신되지 않으므로 여기서 비운다.
                cur.copy(status = status, level = 0f, bass = 0f, amplitude = 0f, activeUsages = usages, commandsPerSec = 0f)
            }
            val st = CaptureState.mutable.value
            Log.d(TAG, "status=${st.status} level=%.2f bass=%.2f fg=%.2f pitch=%.2f pan=%+.2f width=%.2f amp=%.2f cmds=%.0f/s total=$cmdTotal usages=$usages proc=%.2fms"
                .format(st.level, st.bass, st.foreground, st.pitch, st.pan, st.width, st.amplitude, st.commandsPerSec, st.processMs))
            // 폴더블에서 화면이 꺼지지 않는다는 보고를 확인하기 위해 10초마다 화면 상태를 남긴다.
 
            val nowLocked = locked()
            if (nowLocked && !wasLocked) logScreen("잠김(Android는 화면이 잠기면 캡처를 끝낼 수 있음)")
            wasLocked = nowLocked
            if (++watchTicks % 10 == 1) Log.i(TAG, "displays: " + DisplayInfo.describe(this@CaptureService).joinToString(" | "))
            main.postDelayed(this, 1000)
        }
    }
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture("사용자가 멈춤")
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val code = intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_DATA)
                if (code != Activity.RESULT_OK || data == null) {
                    fail("화면 공유(소리 캡처) 동의를 받지 못했습니다")
                    return START_NOT_STICKY
                }
                startCapture(code, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(code: Int, data: Intent) {
        if (running) return
        AppSettings.init(this)
        createChannel()
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            fail("녹음 권한(RECORD_AUDIO)이 없습니다. 소리 캡처에 필요합니다")
            return
        }
        try {
            startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: Exception) {
            fail("포그라운드 서비스를 시작하지 못했습니다: ${e.message}")
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            fail("MediaProjection을 얻지 못했습니다: ${e.message}")
            return
        }
        if (mp == null) {
            fail("MediaProjection이 비어 있습니다")
            return
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // 상태 표시줄 칩으로 멈추거나, 화면이 잠기거나, 다른 공유가 시작되면 여기로 온다.
                main.post { if (projection != null) stopCapture("시스템이 캡처를 끝냈습니다(화면 잠금, 공유 중지 등)") }
            }
        }, main)

        val record = try {
            buildRecord(mp)
        } catch (e: Exception) {
            fail("AudioRecord를 만들지 못했습니다: ${e.message}")
            return
        }
        val probe = probeChannels(mp)
        Log.i(TAG, "capture channels=${record.channelCount} probe: $probe")
        running = true
        this.record = record
        synchronized(health) { health.start(SystemClock.elapsedRealtime()) }
        CaptureState.mutable.value = CaptureUiState(running = true, screenLog = emptyList(), sampleRate = record.sampleRate, channels = record.channelCount, channelProbe = probe)
        thread = Thread({ loop(record) }, "capture").also { it.start() }
        main.postDelayed(watchdog, 1000)
        screenLog.clear(); wasLocked = locked()
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverOn = true
    }

    private fun captureConfig(mp: MediaProjection) = AudioPlaybackCaptureConfiguration.Builder(mp)
        .addMatchingUsage(AudioAttributes.USAGE_GAME)
        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        .build()

    /**
     * 스테레오보다 많은 채널(5.1, 7.1)을 받을 수 있는지 열어만 보고 닫는다. 문서에 캡처 채널 수가 적혀 있지 않아 기기에서 확인한다.
     * 실제 캡처는 언제나 스테레오로 한다(채널 순서가 보장되지 않는 다채널을 섣불리 쓰지 않는다).
     */
    // RECORD_AUDIO는 startCapture()에서 확인한 뒤에만 여기 온다. 실패는 runCatching으로 결과 문장에 담는다.
    @android.annotation.SuppressLint("MissingPermission")
    private fun probeChannels(mp: MediaProjection): String = listOf(6, 8).joinToString(", ") { ch ->
        val r = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48_000)
                        .setChannelIndexMask((1 shl ch) - 1)
                        .build()
                )
                .setAudioPlaybackCaptureConfig(captureConfig(mp))
                .build()
        }
        val rec = r.getOrNull()
        val result = when {
            rec == null -> "${ch}채널 안 됨(${r.exceptionOrNull()?.javaClass?.simpleName})"
            rec.state != AudioRecord.STATE_INITIALIZED -> "${ch}채널 안 됨(초기화 실패)"
            else -> "${ch}채널 열림(${rec.channelCount}ch)"
        }
        rec?.release()
        result
    }

    private fun buildRecord(mp: MediaProjection): AudioRecord {
        val config = captureConfig(mp)
        var lastError: Exception? = null
        for (sr in intArrayOf(48_000, 44_100)) {
            try {
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val r = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(min, sr / 50 * 4) * 2)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
                if (r.state == AudioRecord.STATE_INITIALIZED) return r
                r.release()
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("AudioRecord 초기화 실패")
    }

    private fun loop(record: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val sr = record.sampleRate
        val report = VibratorReport.read(this)
        val output = HapticOutput(this, report)
        var settings = AppSettings.current
        var mode = AppSettings.resolveMode(report)
        fun newPipeline() = HapticPipeline(
            sampleRate = sr,
            mode = mode,
            settings = settings.hapticSettings(),
            chunkFrames = (settings.chunkMs / 10).coerceIn(1, 10),
            minControlPointMs = report.envelopeMinControlPointMs ?: 10,
            primitiveDurationsMs = AppSettings.primitiveDurations(report),
            amplitudeControl = report.hasAmplitudeControl,
        ).apply { gainDb = settings.gainDb; effectsThresholdDb = settings.effectsThresholdDb }
        var pipeline = newPipeline()
        // 10ms 분량(스테레오 16비트)씩 읽는다.
        val frameSamples = sr / 100
        val stereo = ShortArray(frameSamples * 2)
        val stereoF = FloatArray(frameSamples * 2)
        var lastUi = 0L
        var procNs = 0L
        var procCount = 0
        var cmdCount = 0
        var cmdWindowStart = SystemClock.elapsedRealtime()
        var cmdRate = 0f
        var lastFeatures: app.soundalive.core.FrameFeatures? = null
        var lastAmp = 0f
        var lastKind = ""
        var lastKindAt = 0L
        var lastLevel = 0f
        val hits = ArrayDeque<String>()
        var engine: DeviceHapticEngine? = null
        var engineNote: String? = null
        fun updateEngine() {
            val want = settings.mode == app.soundalive.ModeChoice.DEVICE_ENGINE && settings.enabled
            if (want && engine == null) {
                engine = runCatching { DeviceHapticEngine.create(this, sr, settings.engineVolume) }
                    .onFailure { engineNote = "기기 햅틱 엔진을 켜지 못해 대역 분담으로 냅니다: ${it.message}"; Log.w(TAG, "engine failed", it) }
                    .getOrNull()
                if (engine != null) { engineNote = null; output.stop() }
            } else if (!want && engine != null) {
                engine?.release(); engine = null
            }
            engine?.setVolume(settings.engineVolume)
            engineOn = engine != null
        }
        HapticTrace.clear()
        updateEngine()

        try {
            record.startRecording()
            while (running) {
                val n = record.read(stereo, 0, stereo.size, AudioRecord.READ_BLOCKING)
                if (n <= 0) {
                    if (n < 0) throw IllegalStateException("AudioRecord.read 오류 $n")
                    continue
                }
                val t0 = System.nanoTime()
                val nowMs = SystemClock.elapsedRealtime()
                // 설정이 바뀌면 변환기를 다시 만든다(세기 상한·끄기는 즉시 반영).
                val now = AppSettings.current
                if (now != settings) {
                    val modeChanged = now.mode != settings.mode || now.chunkMs != settings.chunkMs
                    settings = now
                    if (modeChanged) {
                        mode = AppSettings.resolveMode(report)
                        output.execute(VibrationCommand.Stop)
                        pipeline = newPipeline()
                    } else {
                        pipeline.settings = now.hapticSettings()
                        pipeline.gainDb = now.gainDb
                        pipeline.effectsThresholdDb = now.effectsThresholdDb
                    }
                    if (!now.enabled) output.stop()
                    updateEngine()
                }
                // 기기 햅틱 엔진: 받은 소리를 그대로(작게) 다시 내보내 기기가 진동을 만들게 한다. 우리 진동은 내지 않는다.
                engine?.write(stereo, n)
                val frames = n / 2
                for (i in 0 until frames * 2) stereoF[i] = stereo[i] / 32768f
                pipeline.processStereo(stereoF, 0, frames) { step ->
                    lastFeatures = step.features
                    lastAmp = step.frame.amplitude
                    if (screenOffAt >= 0) framesWhileOff++
                    synchronized(health) { health.onFrame(nowMs, step.features.peak) }
                    val c = step.command
                    if (engine == null && c != null) {
                        output.execute(c)
                        cmdCount++
                        cmdTotal++
                        if (screenOffAt >= 0) cmdsWhileOff++
                        when (c) {
                            is VibrationCommand.Primitive -> {
                                lastKind = output.lastPrimitive ?: c.kind.label; lastLevel = c.scale; lastKindAt = nowMs
                                hits.addFirst("%s %.0f%%".format(lastKind, c.scale * 100)); while (hits.size > 12) hits.removeLast()
                            }
                            is VibrationCommand.Composition -> {
                                lastKind = output.lastPrimitive ?: "primitive"; lastLevel = c.parts.maxOf { it.scale }; lastKindAt = nowMs
                                hits.addFirst("%s %.0f%%".format(lastKind, lastLevel * 100)); while (hits.size > 12) hits.removeLast()
                            }
                            is VibrationCommand.Waveform -> if (nowMs - lastKindAt > 80) { lastKind = "세기 파형"; lastLevel = c.amplitudes.max() / 255f; lastKindAt = nowMs }
                            VibrationCommand.Stop -> { lastKind = "멈춤"; lastLevel = 0f; lastKindAt = nowMs }
                            else -> { lastKind = c.javaClass.simpleName; lastKindAt = nowMs }
                        }
                    }
                    HapticTrace.frame(nowMs, step.features, step.frame.amplitude, if (engine != null) "engine" else HapticTrace.describe(c))
                }
                procNs += System.nanoTime() - t0
                procCount++

                val ms = SystemClock.elapsedRealtime()
                if (ms - cmdWindowStart >= 1000) {
                    cmdRate = cmdCount * 1000f / (ms - cmdWindowStart)
                    cmdCount = 0
                    cmdWindowStart = ms
                }
                if (ms - lastUi > 50) {
                    lastUi = ms
                    val f = lastFeatures
                    CaptureState.mutable.value = CaptureState.mutable.value.copy(
                        running = true,
                        level = f?.loudness ?: 0f,
                        bass = f?.bass ?: 0f,
                        pitch = f?.pitch ?: 0f,
                        pitchHz = f?.f0Hz ?: 0f,
                        tonality = f?.tonality ?: 0f,
                        pitchPeriodMs = pipeline.pitchPlanner?.periodMs ?: 0f,
                        pan = f?.pan ?: 0f,
                        width = f?.width ?: 0f,
                        foreground = f?.foreground ?: 0f,
                        bandBass = f?.bass ?: 0f,
                        bandLowMid = f?.lowMid ?: 0f,
                        bandMid = f?.mid ?: 0f,
                        bandHigh = f?.high ?: 0f,
                        outputKind = if (engine != null) "기기 햅틱 엔진" else if (ms - lastKindAt < 300) lastKind else "",
                        outputLevel = if (engine != null) 0f else if (lastKind == "세기 파형") lastAmp else lastLevel,
                        recentHits = hits.toList(),
                        engineLike = pipeline.bandPlanner?.rumbleRoughness ?: 0f,
                        engineActive = engine != null,
                        engineNote = engineNote,
                        amplitude = lastAmp,
                        sampleRate = sr,
                        bufferMs = record.bufferSizeInFrames * 1000f / sr,
                        processMs = if (procCount > 0) procNs / 1e6f / procCount else 0f,
                        commandsPerSec = cmdRate,
                        activeUsages = usages,
                        mode = if (engine != null) "DEVICE_ENGINE" else mode.name,
                    )
                    procNs = 0; procCount = 0
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w(TAG, "capture loop failed", e)
                main.post { fail("캡처 중 오류: ${e.message}") }
            }
        } finally {
            output.stop()
            engine?.release()
            engineOn = false
            runCatching { record.stop() }
            record.release()
            this.record = null
        }
    }

    private var receiverOn = false
    private fun unregisterScreen() {
        if (receiverOn) { runCatching { unregisterReceiver(screenReceiver) }; receiverOn = false }
    }

    private fun stopCapture(reason: String) {
        if (screenOffAt >= 0 || locked()) logScreen("캡처 끝남(화면 ${if (screenOffAt >= 0) "꺼진" else "잠긴"} 상태): $reason")
        unregisterScreen()
        running = false
        main.removeCallbacks(watchdog)
        // read()에서 기다리는 중일 수 있으므로 녹음을 먼저 멈춰 풀어 준다.
        runCatching { record?.stop() }
        thread?.join(500)
        thread = null
        val p = projection
        projection = null
        p?.stop()
        CaptureState.mutable.value = CaptureState.mutable.value.copy(running = false, stoppedReason = reason, amplitude = 0f)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        running = false
        main.removeCallbacks(watchdog)
        runCatching { record?.stop() }
        val p = projection
        projection = null
        p?.stop()
        unregisterScreen()
        CaptureState.mutable.value = CaptureState.mutable.value.copy(running = false, error = message)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        if (running) stopCapture("서비스 종료")
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "소리 캡처", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("sound-alive: 소리를 진동으로 바꾸는 중")
            .setContentText("다른 앱의 소리를 받아 진동으로 재생합니다")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "멈춤", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "SoundAliveCapture"
        private const val CHANNEL = "capture"
        private const val NOTIF_ID = 1
        const val ACTION_START = "app.soundalive.START"
        const val ACTION_STOP = "app.soundalive.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            CaptureState.mutable.value = CaptureUiState()
            val i = Intent(context, CaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            if (!CaptureState.state.value.running) return
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }

        fun usageName(u: Int): String = when (u) {
            AudioAttributes.USAGE_GAME -> "GAME"
            AudioAttributes.USAGE_MEDIA -> "MEDIA"
            AudioAttributes.USAGE_UNKNOWN -> "UNKNOWN"
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "SONIFICATION"
            AudioAttributes.USAGE_NOTIFICATION -> "NOTIFICATION"
            AudioAttributes.USAGE_VOICE_COMMUNICATION -> "VOICE_CALL"
            AudioAttributes.USAGE_ALARM -> "ALARM"
            AudioAttributes.USAGE_ASSISTANT -> "ASSISTANT"
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "NAVIGATION"
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> "ACCESSIBILITY"
            else -> "usage $u"
        }

        val CAPTURABLE_USAGES = setOf("GAME", "MEDIA", "UNKNOWN")
    }
}
