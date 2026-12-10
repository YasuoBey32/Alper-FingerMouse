package com.yusufalper.airtouch

import android.app.ActivityManager
import android.app.AlertDialog
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Cokme kaydi: uygulama kapanirsa hatayi dosyaya yazar, bir sonraki acilista gosterir
 * (kopyalayip gondermek icin). Java hatalari tam yigin, native cokmeler Android'in cikis kaydindan.
 */
object CrashLog {
    @Volatile private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                File(app.filesDir, "crash.txt").writeText(
                    "AirTouch ${ver(app)} · Android ${Build.VERSION.RELEASE} · ${Build.MODEL}\nThread: ${t.name}\n\n$sw"
                )
            } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    private fun ver(ctx: Context) = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    } catch (_: Throwable) { "?" }

    /** Bekleyen cokme raporu (bir kez doner). */
    fun take(ctx: Context): String? {
        val f = File(ctx.filesDir, "crash.txt")
        if (f.exists()) {
            val s = f.readText(); f.delete()
            markExits(ctx)
            return s
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val am = ctx.getSystemService(ActivityManager::class.java)
                val p = ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE)
                val last = p.getLong("lastExit", 0L)
                val ex = am.getHistoricalProcessExitReasons(null, 0, 5)
                    .filter { it.timestamp > last }
                    .firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_CRASH }
                markExits(ctx)
                if (ex != null && last != 0L) {
                    val kind = if (ex.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) "Native çökme" else "Çökme"
                    return "AirTouch ${ver(ctx)} · Android ${Build.VERSION.RELEASE} · ${Build.MODEL}\n$kind: ${ex.description ?: "-"}\nİşlem: ${ex.processName}"
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun markExits(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val newest = am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()?.timestamp ?: System.currentTimeMillis()
            ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE).edit().putLong("lastExit", newest).apply()
        } catch (_: Throwable) {}
    }

    fun showIfAny(ctx: Context) {
        val r = take(ctx) ?: return
        AlertDialog.Builder(ctx)
            .setTitle("Uygulama son açılışta kapandı")
            .setMessage(r.take(3000))
            .setPositiveButton("Kopyala") { _, _ ->
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("AirTouch hata", r))
                Toast.makeText(ctx, "Hata kopyalandı, Hark'a yapıştırabilirsin", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Kapat", null)
            .show()
    }
}
