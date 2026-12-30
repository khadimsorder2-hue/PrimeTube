package com.github.libretube.util

import android.content.Intent
import com.github.libretube.LibreTubeApp
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.ui.activities.PrimeCrashReportActivity

class ExceptionHandler(
    private val defaultExceptionHandler: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, exc: Throwable) {
        // OkHttp spawns threads to parse the response headers
        // if an exception is on a thread spawned by OkHttp, there's no apparent other way to catch them
        // work around for Cronet spawning different threads with uncaught Exception when used with Coil
        // for example this catches crashes when there are invalid values in the header
        if (thread.name == OKHTTP_THREAD_NAME) return

        // save the error log
        PreferenceHelper.saveErrorLog(exc.stackTraceToString())

        // PrimeTube: show the crash ON SCREEN. startActivity is an IPC to the
        // system - the report activity launches in a dedicated :crash process
        // even if this process dies right away, so users without adb/PC can
        // screenshot the real stack trace.
        runCatching {
            val context = LibreTubeApp.instance
            context.startActivity(
                Intent(context, PrimeCrashReportActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                    .putExtra(PrimeCrashReportActivity.EXTRA_TRACE, exc.stackTraceToString())
            )
        }

        // throw the exception with the default exception handler to make the app crash
        defaultExceptionHandler?.uncaughtException(thread, exc)
    }

    companion object {
        private const val OKHTTP_THREAD_NAME = "OkHttp Dispatcher"
    }
}
