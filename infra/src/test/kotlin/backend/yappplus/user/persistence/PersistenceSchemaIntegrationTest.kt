package backend.yappplus.user.persistence

import com.zaxxer.hikari.HikariDataSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.postgresql.PGConnection
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource

@Testcontainers
@ActiveProfiles("db")
@SpringBootTest(
    classes = [PersistenceSchemaIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
    ],
)
class PersistenceSchemaIntegrationTest {
    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Test
    fun `Flyway 스키마와 JPA 모델이 일치한다`() {
        val tableCount = jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = 'public'
              AND table_name IN ('users', 'cohorts', 'memberships', 'membership_status_histories')
            """.trimIndent(),
            Int::class.java,
        )

        assertEquals(4, tableCount)
    }

    @Test
    fun `정규화된 전화번호와 OIDC 계정 정보를 저장할 수 있다`() {
        val insertedRows = jdbcTemplate.update(
            """
            INSERT INTO users (name, phone_number, oidc_provider, oidc_subject, oidc_email)
            VALUES (?, ?, ?, ?, ?)
            """.trimIndent(),
            "테스트 회원",
            "+821012345678",
            "APPLE",
            "apple-subject",
            "member@privaterelay.appleid.com",
        )

        assertEquals(1, insertedRows)
    }

    @Test
    fun `이메일 동의를 받지 않은 OIDC 계정도 저장할 수 있다`() {
        val insertedRows = jdbcTemplate.update(
            """
            INSERT INTO users (name, phone_number, oidc_provider, oidc_subject, oidc_email)
            VALUES (?, ?, ?, ?, ?)
            """.trimIndent(),
            "이메일 미제공 회원",
            "+821012345679",
            "KAKAO",
            "kakao-subject",
            null,
        )

        assertEquals(1, insertedRows)
    }

    @Test
    fun `PostgreSQL 서버 prepared statement를 비활성화한다`() {
        val hikariDataSource = dataSource as HikariDataSource
        assertEquals("0", hikariDataSource.dataSourceProperties["prepareThreshold"].toString())

        dataSource.connection.use { connection ->
            assertEquals(0, connection.unwrap(PGConnection::class.java).prepareThreshold)
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(
        UserJpaEntity::class,
        CohortJpaEntity::class,
        MembershipJpaEntity::class,
        MembershipStatusHistoryJpaEntity::class,
    )
    class TestApplication

    companion object {
        @Container
        @ServiceConnection
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
