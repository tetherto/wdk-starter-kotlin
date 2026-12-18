package to.tether.wdk.starter

import android.content.Context
import android.content.Intent
import to.holepunch.bare.kit.Worklet
import to.tether.wdk.core.WdkSession
import to.tether.wdk.worklet.WdkCore
import to.tether.wdk.worklet.start
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Debug builds only: a core whose worklet can be killed behind its back, and a deadline that a
 * launch option sets, to try what the app does when the worklet dies or does not answer.
 * Release builds use the generated `WdkCore(context)` factory and the app's own deadlines.
 */
internal object WorkletDebug {
    /** Extra of the launch intent: the deadline of every call that takes one, in milliseconds. */
    private const val READ_TIMEOUT_EXTRA = "wdkReadTimeoutMs"

    /** Extra of the launch intent: how long the next worklet start waits first, in milliseconds. */
    private const val START_DELAY_EXTRA = "wdkStartDelayMs"

    @Volatile
    private var worklet: Worklet? = null

    /**
     * The deadline set at launch, or null to use the app's own. Zero makes every call time out
     * at once, with nothing sent to the worklet:
     * `adb shell am start -n to.tether.wdk.starter/.MainActivity --ei wdkReadTimeoutMs 0`
     */
    @Volatile
    var readTimeout: Duration? = null
        private set

    /** A wait before the next worklet start, so that a call hangs long enough to cancel it or to meet its deadline. */
    @Volatile
    private var startDelay: Duration? = null

    /** Reads the options of a launch, also of one that reaches the running activity (`--activity-single-top`). */
    fun readLaunchOptions(intent: Intent) {
        if (intent.hasExtra(READ_TIMEOUT_EXTRA)) {
            readTimeout = intent.getIntExtra(READ_TIMEOUT_EXTRA, 0).milliseconds
        }
        if (intent.hasExtra(START_DELAY_EXTRA)) {
            startDelay = intent.getIntExtra(START_DELAY_EXTRA, 0).milliseconds
        }
    }

    /** Creates the core the way the generated factory does, and keeps the Bare Kit worklet of each start. */
    fun createCore(context: Context): WdkCore {
        val appContext = context.applicationContext

        return to.tether.wdk.core.WdkCore { register ->
            startDelay?.let {
                startDelay = null
                delay(it)
            }
            val started = start(appContext, timeout = 20.seconds, handlers = register)
            worklet = started.worklet

            WdkSession(started.rpc, started.ipc)
        }
    }

    /** Kills the running worklet without telling the core, as a crash would. */
    val killWorklet: (() -> Unit)? = { worklet?.terminate() }
}
