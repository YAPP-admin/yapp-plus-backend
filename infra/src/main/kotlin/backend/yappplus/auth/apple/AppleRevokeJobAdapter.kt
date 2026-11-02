package backend.yappplus.auth.apple

import backend.yappplus.auth.application.AppleRevokeJobPort
import backend.yappplus.auth.application.AppleRevokeJobResult
import java.time.Clock
import java.time.Instant

internal class AppleRevokeJobAdapter(
    private val enqueueExpired: (Instant) -> Int,
    private val dispatch: () -> Int,
    private val cleanup: (Instant) -> Int,
    private val unresolved: () -> Int,
    private val enabled: Boolean,
    private val clock: Clock = Clock.systemUTC(),
) : AppleRevokeJobPort {
    override fun runOnce(): AppleRevokeJobResult {
        if (!enabled) return AppleRevokeJobResult(0, 0, unresolved())
        var expired = 0
        var processed = 0
        var failure: Exception? = null
        fun attempt(action: () -> Unit) {
            try { action() } catch (error: Exception) {
                val previous = failure
                if (previous == null) failure = error else previous.addSuppressed(error)
            }
        }
        attempt { expired = enqueueExpired(clock.instant()) }
        attempt { processed = dispatch() }
        attempt { cleanup(clock.instant()) }
        failure?.let { throw it }
        return AppleRevokeJobResult(expired, processed, unresolved())
    }
}
