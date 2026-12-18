package to.tether.wdk.starter

import android.content.Context
import android.content.Intent
import to.tether.wdk.worklet.WdkCore

import kotlin.time.Duration

/** Release builds have no debug actions: the core comes from the generated factory. */
internal object WorkletDebug {
    val readTimeout: Duration? = null

    fun readLaunchOptions(intent: Intent) {}

    fun createCore(context: Context): WdkCore = WdkCore(context)

    val killWorklet: (() -> Unit)? = null
}
