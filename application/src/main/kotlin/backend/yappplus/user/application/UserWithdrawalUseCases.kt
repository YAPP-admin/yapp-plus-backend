package backend.yappplus.user.application

import backend.yappplus.user.UserId
import java.time.Clock
import java.time.Instant

/** The adapter commits the withdrawal before returning. */
fun interface UserWithdrawalPort {
    fun withdraw(userId: UserId, now: Instant)
}

class UserAlreadyWithdrawnException : RuntimeException("User account has already been withdrawn.")
class UserWithdrawalPersistenceException(cause: Throwable) : RuntimeException("User withdrawal could not be completed.", cause)

class UserWithdrawalService(
    private val port: UserWithdrawalPort,
    private val clock: Clock,
) {
    fun withdraw(userId: UserId) = port.withdraw(userId, clock.instant())
}
