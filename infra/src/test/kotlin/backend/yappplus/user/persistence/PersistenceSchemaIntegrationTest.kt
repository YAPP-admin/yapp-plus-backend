package backend.yappplus.user.persistence

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import com.navercorp.fixturemonkey.kotlin.setExp
import com.zaxxer.hikari.HikariDataSource
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.postgresql.PGConnection
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource

@ActiveProfiles("db")
@SpringBootTest(
    classes = [PersistenceSchemaIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
    ],
)
@Transactional
@ApplyExtension(SpringExtension::class)
class PersistenceSchemaIntegrationTest @Autowired constructor(
    private val dataSource: DataSource,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val fixtureMonkey = FixtureMonkey.builder()
        .plugin(KotlinPlugin())
        .build()

    given("Flyway가 적용된 PostgreSQL") {
        `when`("JPA가 사용하는 테이블을 조회하면") {
            then("모든 테이블이 생성되어 있다") {
                val tableCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.tables
                    WHERE table_schema = 'public'
                      AND table_name IN ('users', 'cohorts', 'memberships', 'membership_status_histories')
                    """.trimIndent(),
                    Int::class.java,
                )

                tableCount shouldBe 4
            }
        }
    }

    given("유효한 OIDC 사용자 데이터") {
        `when`("정규화된 전화번호와 이메일을 저장하면") {
            then("사용자 행이 저장된다") {
                val user = fixtureMonkey.userRecord(
                    phoneNumber = "+821012345678",
                    oidcProvider = "APPLE",
                    oidcSubject = "apple-subject",
                    oidcEmail = "member@privaterelay.appleid.com",
                )

                insertUser(jdbcTemplate, user) shouldBe 1
            }
        }

        `when`("OIDC 이메일 없이 저장하면") {
            then("nullable 이메일을 허용한다") {
                val user = fixtureMonkey.userRecord(
                    name = "이메일 미제공 회원",
                    phoneNumber = "+821012345679",
                    oidcProvider = "KAKAO",
                    oidcSubject = "kakao-subject",
                    oidcEmail = null,
                )

                insertUser(jdbcTemplate, user) shouldBe 1
            }
        }
    }

    given("PostgreSQL datasource") {
        `when`("prepared statement 설정을 조회하면") {
            then("서버 prepared statement가 비활성화되어 있다") {
                val hikariDataSource = dataSource as HikariDataSource
                hikariDataSource.dataSourceProperties["prepareThreshold"].toString() shouldBe "0"

                dataSource.connection.use { connection ->
                    connection.unwrap(PGConnection::class.java).prepareThreshold shouldBe 0
                }
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(
        UserJpaEntity::class,
        CohortJpaEntity::class,
        MembershipJpaEntity::class,
        MembershipStatusHistoryJpaEntity::class,
    )
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private data class UserRecord(
    val name: String,
    val phoneNumber: String,
    val oidcProvider: String,
    val oidcSubject: String,
    val oidcEmail: String?,
)

private fun FixtureMonkey.userRecord(
    name: String = "테스트 회원",
    phoneNumber: String,
    oidcProvider: String,
    oidcSubject: String,
    oidcEmail: String?,
): UserRecord = giveMeKotlinBuilder<UserRecord>()
    .setExp(UserRecord::name, name)
    .setExp(UserRecord::phoneNumber, phoneNumber)
    .setExp(UserRecord::oidcProvider, oidcProvider)
    .setExp(UserRecord::oidcSubject, oidcSubject)
    .setExp(UserRecord::oidcEmail, oidcEmail)
    .sample()

private fun insertUser(
    jdbcTemplate: JdbcTemplate,
    user: UserRecord,
): Int = jdbcTemplate.update(
    """
    INSERT INTO users (name, phone_number, oidc_provider, oidc_subject, oidc_email)
    VALUES (?, ?, ?, ?, ?)
    """.trimIndent(),
    user.name,
    user.phoneNumber,
    user.oidcProvider,
    user.oidcSubject,
    user.oidcEmail,
)
