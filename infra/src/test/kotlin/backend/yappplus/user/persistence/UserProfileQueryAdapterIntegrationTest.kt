package backend.yappplus.user.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.application.UserProfileQueryPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest(classes = [UserProfileQueryTestApplication::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class UserProfileQueryAdapterIntegrationTest @Autowired constructor(
    private val port: UserProfileQueryPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    given("기존 기수 소속이 있는 사용자") {
        `when`("Member 심사 기록이 없고 Membership.member_id가 null이면") {
            then("레거시 소속의 상태와 nullable 직군을 반환한다") {
                val user = profileUser(jdbc)
                val generation = profileGeneration(jdbc)
                profileMembership(jdbc, user, generation, "COMPLETED_MEMBER", null)
                val result = port.find(UserId(user))!!
                result.memberships.single().status shouldBe MembershipStatus.COMPLETED_MEMBER
                result.memberships.single().position shouldBe null
                result.allMembershipsWithdrawn shouldBe false
            }
        }
        `when`("승인된 Member와 member_id 없는 기존 소속이 있으면") {
            then("member_id 대신 user_id로 기존 소속을 조회한다") {
                val user = profileUser(jdbc)
                val generation = profileGeneration(jdbc)
                profileMember(jdbc, user, "APPROVED")
                profileMembership(jdbc, user, generation, "PLAYER", "SERVER")
                port.find(UserId(user))!!.memberships.single().generationId shouldBe generation
            }
        }
    }
    given("심사 결과로 소속 후보가 제외되는 사용자") {
        listOf("PENDING", "REJECTED").forEach { reviewStatus ->
            `when`("심사 상태가 $reviewStatus 이고 기존 소속 행이 남아 있으면") {
                then("사용자 행은 유지하고 소속 목록은 비워 200/null 조회를 가능하게 한다") {
                    val user = profileUser(jdbc)
                    val generation = profileGeneration(jdbc)
                    profileMember(jdbc, user, reviewStatus)
                    profileMembership(jdbc, user, generation, "PLAYER", "SERVER")
                    val result = port.find(UserId(user))!!
                    result.userId shouldBe user
                    result.memberships shouldBe emptyList()
                    result.allMembershipsWithdrawn shouldBe false
                }
            }
        }
        `when`("WITHDRAWN 소속만 있으면") {
            then("모든 기수 탈퇴 여부를 true로 반환한다") {
                val user = profileUser(jdbc)
                val generation = profileGeneration(jdbc)
                profileMembership(jdbc, user, generation, "WITHDRAWN", null)
                val result = port.find(UserId(user))!!
                result.memberships shouldBe emptyList()
                result.allMembershipsWithdrawn shouldBe true
            }
        }
    }
    given("삭제된 사용자") {
        `when`("프로필을 조회하면") {
            then("소속 없는 유효 사용자와 구분해 사용자 자체를 반환하지 않는다") {
                val user = profileUser(jdbc)
                jdbc.update("UPDATE users SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", user)
                port.find(UserId(user)) shouldBe null
            }
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(JdbcUserProfileQueryAdapter::class)
internal class UserProfileQueryTestApplication {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private val profileFixtureSequence = AtomicInteger(80_000)
private fun profileUser(jdbc: JdbcTemplate): Long {
    val suffix = profileFixtureSequence.incrementAndGet()
    return jdbc.queryForObject(
        """INSERT INTO users(name, phone_number, oidc_provider, oidc_subject)
           VALUES ('프로필테스트', ?, 'KAKAO', ?) RETURNING id""".trimIndent(),
        Long::class.java, "+8210${suffix}000", "profile-$suffix",
    )!!
}

private fun profileGeneration(jdbc: JdbcTemplate): Long {
    val suffix = profileFixtureSequence.incrementAndGet()
    val start = LocalDate.of(2040, 1, 1).plusDays((suffix - 80_000L) * 10)
    return jdbc.queryForObject(
        """INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
           VALUES (?, '프로필 테스트 기수', ?, ?) RETURNING id""".trimIndent(),
        Long::class.java, suffix, start, start.plusDays(5),
    )!!
}

private fun profileMember(jdbc: JdbcTemplate, userId: Long, status: String) {
    if (status == "PENDING") {
        jdbc.update("INSERT INTO members(user_id, review_status) VALUES (?, 'PENDING')", userId)
    } else if (status == "APPROVED") {
        jdbc.update("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_at)
            VALUES (?, 'APPROVED', 'AUTOMATIC', 'PLAYER', CURRENT_TIMESTAMP)""".trimIndent(), userId)
    } else {
        val staffId = jdbc.queryForObject(
            """INSERT INTO staff(login_id, password_hash)
               VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(),
            Long::class.java, "profile-staff-${profileFixtureSequence.incrementAndGet()}",
        )!!
        jdbc.update("""INSERT INTO members(user_id, review_status, review_source, reviewed_by_staff_id,
            reviewed_at, rejection_reason) VALUES (?, 'REJECTED', 'STAFF', ?, CURRENT_TIMESTAMP, '테스트 거절')""".trimIndent(),
            userId, staffId)
    }
}

private fun profileMembership(jdbc: JdbcTemplate, userId: Long, generationId: Long, status: String,
                              position: String?) {
    val at = Timestamp.from(Instant.parse("2026-01-01T00:00:00Z"))
    jdbc.update("""INSERT INTO memberships(user_id, generation_id, joined_as, status, position,
        joined_at, status_changed_at, withdrawn_at)
        VALUES (?, ?, 'PLAYER', ?, ?, ?, ?, ?)""".trimIndent(), userId, generationId, status,
        position, at, at, if (status == "WITHDRAWN") at else null)
}
