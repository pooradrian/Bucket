package com.bucket.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class RecordedAudio(val file: File, val durationMs: Long)

class AudioRecorder(private val context: Context) {
    private val sampleRate = 16000
    private val maxMs = 5 * 60 * 1000L

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var file: File? = null
    private var startedAt = 0L
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Microphone permission was denied.")
        }
        if (running) error("Already recording")
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufSize = maxOf(minBuf, sampleRate)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                error("Could not open the microphone")
            }
            val out = File.createTempFile("voice", ".wav", context.cacheDir)
            val raf = RandomAccessFile(out, "rw")
            raf.setLength(0)
            raf.write(ByteArray(44))
            record = rec
            file = out
            running = true
            startedAt = System.currentTimeMillis()
            rec.startRecording()
            thread = Thread {
                val buf = ByteArray(bufSize)
                try {
                    while (running && System.currentTimeMillis() - startedAt < maxMs) {
                        val n = rec.read(buf, 0, buf.size)
                        if (n > 0) raf.write(buf, 0, n) else if (n < 0) break
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        val dataLen = (raf.length() - 44).toInt().coerceAtLeast(0)
                        raf.seek(0)
                        raf.write(wavHeader(dataLen))
                        raf.close()
                    } catch (_: Exception) {
                    }
                }
            }.also { it.start() }
        } catch (e: Exception) {
            teardown(delete = true)
            throw e
        }
    }

    @Synchronized
    fun stop(): RecordedAudio {
        val out = file
        if (!running || out == null) error("Not recording")
        val duration = minOf(System.currentTimeMillis() - startedAt, maxMs)
        teardown(delete = false)
        return RecordedAudio(out, duration)
    }

    @Synchronized
    fun cancel() {
        teardown(delete = true)
    }

    private fun teardown(delete: Boolean) {
        running = false
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        // Wait for writer thread to patch the WAV header before caller reads it.
        try {
            thread?.join(2000)
        } catch (_: InterruptedException) {
        }
        record?.release()
        record = null
        thread = null
        if (delete) {
            file?.delete()
            file = null
        }
    }

    private fun wavHeader(dataLen: Int): ByteArray {
        val byteRate = sampleRate * 2
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataLen)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataLen)
        }.array()
    }
}
