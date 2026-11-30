package backend.yappplus.staff.persistence

import backend.yappplus.auth.persistence.SecureRandomTokenGenerator
import backend.yappplus.staff.StaffId
import backend.yappplus.staff.StaffLoginId
import backend.yappplus.staff.application.StaffAccessTokenAuthenticationPort
import backend.yappplus.staff.application.StaffLoginPort
import backend.yappplus.staff.application.StaffSessionPort
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant

@SpringBootTest(
    classes = [StaffPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class StaffPersistenceAdapterIntegrationTest @Autowired constructor(
    private val loginPort: StaffLoginPort,
    private val sessionPort: StaffSessionPort,
    private val accessTokenPort: StaffAccessTokenAuthenticationPort,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val now = Instant.parse("2026-10-22T00:00:00Z")

    given("DBA SQL로 생성한 독립 Staff 계정") {
        val staffId = insertStaff(jdbcTemplate, "ExactCaseStaff", "correct-password")

        then("정확한 로그인 아이디와 비밀번호만 인증한다") {
            loginPort.authenticateAndIssue(
                StaffLoginId("ExactCaseStaff"),
                "correct-password",
                now,
            )?.staff?.id shouldBe StaffId(staffId)
            loginPort.authenticateAndIssue(StaffLoginId("exactcasestaff"), "correct-password", now) shouldBe null
            loginPort.authenticateAndIssue(StaffLoginId("ExactCaseStaff"), "wrong-password", now) shouldBe null
            loginPort.authenticateAndIssue(StaffLoginId("unknown-staff"), "wrong-password", now) shouldBe null
        }

        `when`("복수 Staff 세션을 발급하고 하나를 로그아웃하면") {
            val first = loginPort.authenticateAndIssue(
                StaffLoginId("ExactCaseStaff"),
                "correct-password",
                now,
            )!!.accessToken
            val second = loginPort.authenticateAndIssue(
                StaffLoginId("ExactCaseStaff"),
                "correct-password",
                now.plusSeconds(1),
            )!!.accessToken

            then("원문 token은 저장하지 않고 현재 세션만 폐기한다") {
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM staff_sessions WHERE access_token_hash IN (?, ?)",
                    Int::class.java,
                    first,
                    second,
                ) shouldBe 0
                accessTokenPort.authenticate(first) shouldBe StaffId(staffId)
                accessTokenPort.authenticate(second) shouldBe StaffId(staffId)

                sessionPort.revoke(first)

                accessTokenPort.authenticate(first) shouldBe null
                accessTokenPort.authenticate(second) shouldBe StaffId(staffId)
            }
        }

        `when`("DBA가 비밀번호를 재설정하고 기존 세션을 폐기하면") {
            val previousToken = loginPort.authenticateAndIssue(
                StaffLoginId("ExactCaseStaff"),
                "correct-password",
                now,
            )!!.accessToken
            jdbcTemplate.update(
                "UPDATE staff SET password_hash = crypt(?, gen_salt('bf', 12)) WHERE id = ?",
                "new-password",
                staffId,
            )
            jdbcTemplate.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)

            then("기존 비밀번호와 token을 거부하고 새 비밀번호로만 세션을 발급한다") {
                accessTokenPort.authenticate(previousToken) shouldBe null
                loginPort.authenticateAndIssue(StaffLoginId("ExactCaseStaff"), "correct-password", now) shouldBe null
                loginPort.authenticateAndIssue(
                    StaffLoginId("ExactCaseStaff"),
                    "new-password",
                    now,
                )?.staff?.id shouldBe StaffId(staffId)
            }
        }
    }

    given("pgcrypto가 연결 검색 경로에 없는 별도 스키마에 설치된 경우") {
        then("기존 비밀번호로 세션을 발급하고 잘못된 자격 증명은 거부한다") {
            val staffId = insertStaff(jdbcTemplate, "SeparateSchemaStaff", "correct-password")
            jdbcTemplate.execute("CREATE SCHEMA extensions")
            jdbcTemplate.execute("ALTER EXTENSION pgcrypto SET SCHEMA extensions")
            jdbcTemplate.execute("SET LOCAL search_path TO public, pg_catalog")

            loginPort.authenticateAndIssue(StaffLoginId("SeparateSchemaStaff"), "correct-password", now)
                ?.staff?.id shouldBe StaffId(staffId)
            loginPort.authenticateAndIssue(StaffLoginId("SeparateSchemaStaff"), "wrong-password", now) shouldBe null
            loginPort.authenticateAndIssue(StaffLoginId("unknown-staff"), "wrong-password", now) shouldBe null
        }
    }

    given("일반 User access token 문자열") {
        then("Staff 세션에 없으므로 인증하지 않는다") {
            accessTokenPort.authenticate("user-access-token") shouldBe null
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [StaffSessionJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [StaffSessionJpaRepository::class])
    @Import(
        SecureRandomTokenGenerator::class,
        PostgresStaffLoginAdapter::class,
        JpaStaffSessionAdapter::class,
        StaffSessionJpaEntity::class,
    )
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun insertStaff(jdbcTemplate: JdbcTemplate, loginId: String, password: String): Long =
    jdbcTemplate.queryForObject(
        "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt(?, gen_salt('bf', 12))) RETURNING id",
        Long::class.java,
        loginId,
        password,
    )!!
