package com.yusufalper.airtouch

import android.os.Handler
import android.os.Looper

/** Kamera servisi ile erisilebilirlik servisi arasindaki ayni-surec kopru. */
object AirBus {
    interface Sink {
        fun onState(s: EngineState, hand: Hand?)
        fun onActions(a: List<Act>)
        fun onRunning(running: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile var sink: Sink? = null
    @Volatile var running = false
        private set
    @Volatile var fps = 0f
    @Volatile var procMs = 0f
    @Volatile var far = false
    @Volatile var modelMs = 0f
    @Volatile var delegate = ""
    @Volatile var lastError: String? = null
    var statusListener: (() -> Unit)? = null

    fun setRunning(r: Boolean) {
        running = r
        main.post { sink?.onRunning(r); statusListener?.invoke() }
    }

    fun publish(s: EngineState, hand: Hand?, acts: List<Act>) {
        main.post {
            val k = sink ?: return@post
            k.onState(s, hand)
            if (acts.isNotEmpty()) k.onActions(acts)
        }
    }

    fun error(msg: String) {
        lastError = msg
        main.post { statusListener?.invoke() }
    }
}
