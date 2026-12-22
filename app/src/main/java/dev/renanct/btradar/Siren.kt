package dev.renanct.btradar

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Sirene alta tocada no fone Bluetooth (rota de midia) com volume no maximo.
 * Onda senoidal saturada (quase quadrada) entre 1.8 e 4.4 kHz: faixa onde
 * o ouvido e mais sensivel e o alto-falante do fone rende mais.
 */
class Siren(private val ctx: Context) {
    enum class Side(val label: String) { BOTH("Ambos"), LEFT("Esquerdo"), RIGHT("Direito") }

    @Volatile var side = Side.BOTH
    @Volatile var pattern = 0 // 0 = sirene, 1 = bipes
    @Volatile private var running = false
    private var thread: Thread? = null
    private var savedVolume = -1
    private val am = ctx.getSystemService(AudioManager::class.java)

    val isRunning get() = running
    val patternName get() = if (pattern == 0) "Sirene" else "Bipes"

    fun start() {
        if (running) return
        try {
            savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                AudioManager.FLAG_SHOW_UI
            )
        } catch (_: Throwable) {}
        running = true
        thread = Thread({ loop() }, "siren").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        if (!running) return
        running = false
        try { thread?.join(600) } catch (_: Throwable) {}
        thread = null
        if (savedVolume >= 0) {
            try { am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0) } catch (_: Throwable) {}
        }
    }

    private fun loop() {
        val sr = 44100
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf, 16384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            running = false
            return
        }
        track.play()
        val frames = 1024
        val buf = ShortArray(frames * 2)
        var phase = 0.0
        var n = 0L
        while (running) {
            val pat = pattern
            val sd = side
            for (i in 0 until frames) {
                val time = n.toDouble() / sr
                val freq: Double
                val gate: Double
                if (pat == 0) {
                    val cyc = time % 0.8
                    freq = if (cyc < 0.4) 1800.0 + 2600.0 * (cyc / 0.4) else 4400.0 - 2600.0 * ((cyc - 0.4) / 0.4)
                    gate = 1.0
                } else {
                    val cyc = time % 0.22
                    freq = if ((time % 1.0) < 0.5) 3150.0 else 2650.0
                    gate = if (cyc < 0.11) 1.0 else 0.0
                }
                phase += 2.0 * PI * freq / sr
                if (phase > 2.0 * PI) phase -= 2.0 * PI
                val s = (sin(phase) * 2.4).coerceIn(-1.0, 1.0) * gate * 0.97
                val v = (s * 32767).toInt().toShort()
                buf[2 * i] = if (sd != Side.RIGHT) v else 0
                buf[2 * i + 1] = if (sd != Side.LEFT) v else 0
                n++
            }
            track.write(buf, 0, buf.size)
        }
        try { track.pause(); track.flush(); track.stop() } catch (_: Throwable) {}
        track.release()
    }
}

/**
 * "Contador Geiger": vibra (e opcionalmente bipa no alto-falante do celular)
 * mais rapido quanto mais forte o sinal do alvo.
 */
class Geiger(private val ctx: Context) {
    var vibrate = true
    var beep = false
    /** 0..1, ou null quando nao ha sinal recente */
    var strength: Float? = null

    private val h = Handler(Looper.getMainLooper())
    private val vib: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    private var click: AudioTrack? = null

    private val tick = object : Runnable {
        override fun run() {
            val s = strength
            var delay = 600L
            if (s != null) {
                delay = (1150 - 1080 * s).toLong().coerceIn(70, 1150)
                if (vibrate) try {
                    vib?.vibrate(VibrationEffect.createOneShot((20 + 40 * s).toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
                } catch (_: Throwable) {}
                if (beep) playClick()
            }
            h.postDelayed(this, delay)
        }
    }

    fun start() {
        h.removeCallbacks(tick)
        h.post(tick)
    }

    fun stop() {
        h.removeCallbacks(tick)
        try { click?.release() } catch (_: Throwable) {}
        click = null
    }

    private fun buildClick(): AudioTrack? {
        val sr = 44100
        val len = sr * 35 / 1000
        val data = ShortArray(len) { i ->
            val t = i.toDouble() / sr
            (sin(2 * PI * 2300 * t) * exp(-t * 90) * 30000).toInt().toShort()
        }
        return try {
            val tr = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(len * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            tr.write(data, 0, data.size)
            // tenta forcar o alto-falante do celular (o fone esta conectado)
            val am = ctx.getSystemService(AudioManager::class.java)
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { tr.setPreferredDevice(it) }
            tr
        } catch (_: Throwable) {
            null
        }
    }

    private fun playClick() {
        if (click == null) click = buildClick()
        val c = click ?: return
        try {
            if (c.playState == AudioTrack.PLAYSTATE_PLAYING) c.stop()
            c.reloadStaticData()
            c.play()
        } catch (_: Throwable) {}
    }
}
