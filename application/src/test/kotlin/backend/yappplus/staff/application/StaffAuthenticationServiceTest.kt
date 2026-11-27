package backend.yappplus.staff.application

import backend.yappplus.staff.Staff
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffLoginId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class StaffAuthenticationServiceTest : BehaviorSpec({
    val now = Instant.parse("2026-10-22T00:00:00Z")

    given("유효한 운영진 자격 증명이 주어지면") {
        val staff = Staff(StaffId(1), StaffLoginId("staff-1"))
        val sessions = FakeStaffSessions()
        val loginPort = FakeStaffLogin(StaffLoginResult(staff, "staff-access-token"))
        val service = StaffAuthenticationService(
            loginPort = loginPort,
            sessionPort = sessions,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        `when`("로그인하면") {
            val result = service.login(StaffLoginCommand("staff-1", "valid-password"))

            then("Staff 전용 세션을 발급한다") {
                result shouldBe StaffLoginResult(staff, "staff-access-token")
                loginPort.authenticatedLoginId shouldBe StaffLoginId("staff-1")
                loginPort.authenticatedAt shouldBe now
            }
        }
    }

    given("존재하지 않거나 비밀번호가 틀린 운영진 자격 증명이 주어지면") {
        val service = StaffAuthenticationService(
            loginPort = FakeStaffLogin(null),
            sessionPort = FakeStaffSessions(),
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        then("같은 인증 실패 예외를 반환한다") {
            shouldThrow<StaffAuthenticationFailedException> {
                service.login(StaffLoginCommand("unknown", "wrong-password"))
            }
        }
    }

    given("bcrypt 입력 한도를 넘는 비밀번호가 주어지면") {
        val service = StaffAuthenticationService(
            loginPort = FakeStaffLogin(null),
            sessionPort = FakeStaffSessions(),
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        then("자격 증명 조회 전에 거부한다") {
            shouldThrow<IllegalArgumentException> {
                service.login(StaffLoginCommand("staff-1", "가".repeat(25)))
            }
        }
    }

    given("현재 운영진 access token이 주어지면") {
        val sessions = FakeStaffSessions()
        val service = StaffAuthenticationService(
            loginPort = FakeStaffLogin(null),
            sessionPort = sessions,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        `when`("로그아웃하면") {
            service.logout("staff-access-token")

            then("현재 세션만 폐기한다") {
                sessions.revokedToken shouldBe "staff-access-token"
            }
        }
    }
})

private class FakeStaffLogin(private val result: StaffLoginResult?) : StaffLoginPort {
    var authenticatedLoginId: StaffLoginId? = null
    var authenticatedAt: Instant? = null

    override fun authenticateAndIssue(
        loginId: StaffLoginId,
        password: String,
        now: Instant,
    ): StaffLoginResult? {
        authenticatedLoginId = loginId
        authenticatedAt = now
        return result
    }
}

private class FakeStaffSessions : StaffSessionPort {
    var revokedToken: String? = null

    override fun revoke(accessToken: String) {
        revokedToken = accessToken
    }
}
