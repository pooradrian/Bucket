package com.bucket.debug

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.bucket.BucketApp
import com.bucket.Startup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object UsbDebugBridge {
    private const val ACTION = "com.bucket.DEBUG"
    private const val TAG = "BucketUsb"
    private const val TIMEOUT_MS = 45_000L
    private const val MAX_RESULT = 60_000
    private const val LOG_CHUNK = 3_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<Int, BroadcastReceiver.PendingResult>()
    private val nextId = AtomicInteger(1)

    @Volatile
    private var installed = false

    fun install(app: BucketApp) {
        if (installed) return
        installed = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val cmd = intent.getStringExtra("cmd")
                if (cmd.isNullOrBlank()) {
                    resultCode = Activity.RESULT_CANCELED
                    resultData = "usage: am broadcast -a $ACTION -p ${context.packageName} --es cmd '<debugger command>'"
                    return
                }
                val pendingResult = goAsync()
                val id = nextId.getAndIncrement()
                pending[id] = pendingResult
                mainHandler.postDelayed({
                    finish(
                        id,
                        Activity.RESULT_CANCELED,
                        "timed out after ${TIMEOUT_MS / 1000}s; the command may still be running " +
                            "(its output will appear in: adb logcat -s $TAG)",
                    )
                }, TIMEOUT_MS)

                Log.i(TAG, "#$id $ $cmd")
                scope.launch {
                    val outcome = try {
                        when (val startup = app.start()) {
                            is Startup.Ready -> DebuggerEngine.runHeadless(startup.container, cmd)
                            is Startup.Failed -> CommandResult(false, "Startup failed: ${startup.message}")
                            Startup.Loading -> CommandResult(false, "App is still starting")
                        }
                    } catch (e: Exception) {
                        CommandResult(false, e.message ?: e.toString())
                    }
                    val text = outcome.text.ifEmpty { "(no output)" }
                    text.chunked(LOG_CHUNK).forEach { Log.i(TAG, "#$id $it") }
                    mainHandler.post {
                        Toast.makeText(context, DebuggerEngine.toastText(cmd, outcome), Toast.LENGTH_SHORT).show()
                    }
                    finish(id, if (outcome.ok) Activity.RESULT_OK else Activity.RESULT_FIRST_USER, text)
                }
            }
        }
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(ACTION),
            android.Manifest.permission.DUMP,
            null,
            ContextCompat.RECEIVER_EXPORTED,
        )
        Log.i(TAG, "listening for $ACTION")
    }

    private fun finish(id: Int, code: Int, text: String) {
        val result = pending.remove(id) ?: return
        result.resultCode = code
        result.resultData = if (text.length > MAX_RESULT) {
            text.take(MAX_RESULT) + "\n… truncated, full output: adb logcat -s $TAG"
        } else {
            text
        }
        result.finish()
    }
}
