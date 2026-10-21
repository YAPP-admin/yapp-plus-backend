package backend.yappplus.migration

import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.flywaydb.core.api.FlywayException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer

internal class FlywayMigrationMainIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")

    beforeSpec {
        postgres.start()
    }

    afterSpec {
        postgres.stop()
    }

    test("MIGRATE 작업은 V24 데이터베이스의 pending migration을 V25까지 적용하고 검증한다") {
        Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("24"))
            .load()
            .migrate()

        val flyway = Flyway.configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .load()

        executeFlywayOperation(flyway, FlywayOperation.MIGRATE)

        flyway.info().current()?.version?.version shouldBe "25"
        flyway.info().pending().size shouldBe 0
    }

    test("V25는 legacy User 운영 행위자가 남아 있으면 자동 변환하지 않고 중단한다") {
        val legacyPostgres = PostgreSQLContainer("postgres:17-alpine")
        legacyPostgres.start()
        try {
            val flyway = Flyway.configure()
                .dataSource(legacyPostgres.jdbcUrl, legacyPostgres.username, legacyPostgres.password)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("24"))
                .load()
            flyway.migrate()

            val jdbcTemplate = JdbcTemplate(
                DriverManagerDataSource(legacyPostgres.jdbcUrl, legacyPostgres.username, legacyPostgres.password),
            )
            val reviewerId = jdbcTemplate.queryForObject(
                "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('검토자', '+821011111101', 'APPLE', 'legacy-reviewer') RETURNING id",
                Long::class.java,
            )!!
            val memberId = jdbcTemplate.queryForObject(
                "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('회원', '+821011111102', 'APPLE', 'legacy-member') RETURNING id",
                Long::class.java,
            )!!
            jdbcTemplate.update(
                "INSERT INTO members (user_id, review_status, role, reviewed_by_user_id, reviewed_at) VALUES (?, 'APPROVED', 'PLAYER', ?, CURRENT_TIMESTAMP)",
                memberId,
                reviewerId,
            )

            val upgrade = Flyway.configure()
                .dataSource(legacyPostgres.jdbcUrl, legacyPostgres.username, legacyPostgres.password)
                .locations("classpath:db/migration")
                .load()

            shouldThrow<FlywayException> { upgrade.migrate() }
            upgrade.info().current()?.version?.version shouldBe "24"
        } finally {
            legacyPostgres.stop()
        }
    }
})
