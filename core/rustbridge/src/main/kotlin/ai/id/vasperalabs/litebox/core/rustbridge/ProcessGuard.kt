package ai.id.vasperalabs.litebox.core.rustbridge

import android.app.Application

/** Enforces process-isolation invariants so `:phoenix` never loads native UniFFI/JNA libraries. */
object ProcessGuard {
    @Volatile
    private var processNameProvider: () -> String = { Application.getProcessName() }

    /** Returns `true` when [processName] belongs to the `:phoenix` restart process. */
    fun isPhoenixProcess(processName: String): Boolean = processName.endsWith(":phoenix")

    /** Returns `true` when the active process is `:phoenix`. */
    fun isCurrentProcessPhoenix(): Boolean = isPhoenixProcess(processNameProvider())

    /** Throws [IllegalStateException] if [operation] is invoked from the `:phoenix` process. */
    fun requireNonPhoenix(operation: String = "RustCoreBridge") {
        check(!isCurrentProcessPhoenix()) {
            "$operation must not be invoked in :phoenix process"
        }
    }

    internal fun setProcessNameProviderForTests(provider: () -> String) {
        processNameProvider = provider
    }

    internal fun resetForTests() {
        processNameProvider = { Application.getProcessName() }
    }
}
