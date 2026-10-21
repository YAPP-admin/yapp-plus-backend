package backend.yappplus.staff.application

import backend.yappplus.staff.Staff
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffLoginId
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant

data class StaffLoginCommand(
    val loginId: String,
    val password: String,
)

data class StaffLoginResult(
    val staff: Staff,
    val accessToken: String,
)

interface StaffCredentialPort {
    fun authenticate(loginId: StaffLoginId, password: String): Staff?
}

interface StaffSessionPort {
    fun issue(staffId: StaffId, now: Instant): String
    fun revoke(accessToken: String)
}

fun interface StaffAccessTokenAuthenticationPort {
    fun authenticate(accessToken: String): StaffId?
}

class StaffAuthenticationService(
    private val credentialPort: StaffCredentialPort,
    private val sessionPort: StaffSessionPort,
    private val clock: Clock,
) {
    fun login(command: StaffLoginCommand): StaffLoginResult {
        val loginId = StaffLoginId(command.loginId)
        require(command.password.isNotEmpty()) { "Staff password must not be empty." }
        require(command.password.toByteArray(StandardCharsets.UTF_8).size <= MAX_BCRYPT_PASSWORD_BYTES) {
            "Staff password must be $MAX_BCRYPT_PASSWORD_BYTES UTF-8 bytes or fewer."
        }

        val staff = credentialPort.authenticate(loginId, command.password)
            ?: throw StaffAuthenticationFailedException()
        val staffId = requireNotNull(staff.id) { "Authenticated staff must have an id." }
        return StaffLoginResult(staff, sessionPort.issue(staffId, clock.instant()))
    }

    fun logout(accessToken: String) {
        require(accessToken.isNotBlank()) { "Staff access token must not be blank." }
        sessionPort.revoke(accessToken)
    }

    private companion object {
        const val MAX_BCRYPT_PASSWORD_BYTES = 72
    }
}

class StaffAuthenticationFailedException : RuntimeException("Staff authentication failed.")
