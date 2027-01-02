package com.aura.aura_ui

/**
 * Where the agent's technical log lines go.
 *
 * - Contract: silent until the app sets [sink]. Android sends it to logcat in `AuraApplication`.
 *   [debug] also turns on the lines that hold whole requests; a release build leaves it off.
 */
object AuraLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    @Volatile
    var sink: ((level: Level, tag: String, message: String, error: Throwable?) -> Unit)? = null

    @Volatile
    var debug: Boolean = false

    fun d(tag: String, message: String, error: Throwable? = null) = write(Level.DEBUG, tag, message, error)
    fun i(tag: String, message: String, error: Throwable? = null) = write(Level.INFO, tag, message, error)
    fun w(tag: String, message: String, error: Throwable? = null) = write(Level.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = write(Level.ERROR, tag, message, error)

    private fun write(level: Level, tag: String, message: String, error: Throwable?) {
        sink?.invoke(level, tag, message, error)
    }
}
