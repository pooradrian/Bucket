package com.bucket.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.bucket.data.settings.AppSettings

class ReplyNotifier(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var ringtone: Ringtone? = null
    private val stopPlayer = Runnable { releasePlayer() }

    fun notifyReply(settings: AppSettings) {
        when (settings.notificationMode) {
            "vibrate" -> vibrate()
            "sound" -> playSound(settings.notificationSound.ifEmpty { null })
            "both" -> {
                vibrate()
                playSound(settings.notificationSound.ifEmpty { null })
            }
        }
    }

    fun playSound(uri: String?, onError: (() -> Unit)? = null) {
        mainHandler.post {
            try {
                releasePlayer()
                val source = if (uri.isNullOrEmpty()) {
                    val actual = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_NOTIFICATION)
                    } else {
                        null
                    }
                    actual ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                } else {
                    Uri.parse(uri)
                } ?: run {
                    onError?.invoke()
                    return@post
                }
                val startedMediaPlayer = runCatching {
                    val next = MediaPlayer()
                    player = next
                    next.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    next.setOnCompletionListener { releasePlayer() }
                    next.setDataSource(context, source)
                    next.prepare()
                    next.start()
                }.isSuccess
                if (!startedMediaPlayer) {
                    releasePlayer()
                    val rt = RingtoneManager.getRingtone(context, source)
                    if (rt != null) {
                        ringtone = rt
                        rt.play()
                    } else {
                        onError?.invoke()
                        return@post
                    }
                }
                mainHandler.postDelayed(stopPlayer, MAX_PLAYBACK_MS)
            } catch (_: Exception) {
                releasePlayer()
                onError?.invoke()
            }
        }
    }

    fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        runCatching {
            vibrator.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun releasePlayer() {
        mainHandler.removeCallbacks(stopPlayer)
        player?.let { current ->
            player = null
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        ringtone?.let { current ->
            ringtone = null
            runCatching { current.stop() }
        }
    }

    companion object {
        private const val MAX_PLAYBACK_MS = 30_000L
    }
}
