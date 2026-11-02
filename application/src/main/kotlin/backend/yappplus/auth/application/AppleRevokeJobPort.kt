package backend.yappplus.auth.application

data class AppleRevokeJobResult(val purgedExpired: Int, val processed: Int, val unresolved: Int)

fun interface AppleRevokeJobPort {
    fun runOnce(): AppleRevokeJobResult
}
