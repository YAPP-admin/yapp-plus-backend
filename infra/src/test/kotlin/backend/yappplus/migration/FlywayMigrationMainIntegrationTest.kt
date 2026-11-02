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

    test("MIGRATE 작업은 V24 데이터베이스의 pending migration을 V38까지 적용하고 Google provider 제약을 검증한다") {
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

        flyway.info().current()?.version?.version shouldBe "38"
        flyway.info().pending().size shouldBe 0
        val jdbcTemplate = JdbcTemplate(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        listOf(
            "ck_users_oidc_provider",
            "ck_registration_tokens_provider",
            "ck_oidc_attempts_provider",
            "ck_oidc_handoffs_provider",
            "ck_oidc_consumptions_provider",
        ).forEach { constraint ->
            val definition = jdbcTemplate.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = ?",
                String::class.java,
                constraint,
            )!!
            check("GOOGLE" in definition) { "$constraint 제약에 GOOGLE이 없습니다: $definition" }
        }
    }

    test("V25는 legacy Staff가 남긴 감사 주체를 제거하고 독립 Staff schema로 전환한다") {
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
            jdbcTemplate.update(
                "INSERT INTO user_global_authorities (user_id, authority, granted_at, granted_by_user_id) VALUES (?, 'SUPER_STAFF', CURRENT_TIMESTAMP, ?)",
                reviewerId,
                reviewerId,
            )

            val upgrade = Flyway.configure()
                .dataSource(legacyPostgres.jdbcUrl, legacyPostgres.username, legacyPostgres.password)
                .locations("classpath:db/migration")
                .load()

            upgrade.migrate()

            upgrade.info().current()?.version?.version shouldBe "38"
            jdbcTemplate.queryForObject(
                "SELECT reviewed_by_staff_id FROM members WHERE user_id = ?",
                Long::class.java,
                memberId,
            ) shouldBe jdbcTemplate.queryForObject(
                "SELECT id FROM staff WHERE login_id = '__legacy_audit__'",
                Long::class.java,
            )
            jdbcTemplate.queryForObject(
                "SELECT review_source FROM members WHERE user_id = ?",
                String::class.java,
                memberId,
            ) shouldBe "STAFF"
            jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.generation_staff') IS NULL",
                Boolean::class.java,
            ) shouldBe true
        } finally {
            legacyPostgres.stop()
        }
    }

    test("V25는 legacy Staff 이력에 없는 User가 감사 주체이면 중단한다") {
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
            val nonStaffActorId = jdbcTemplate.queryForObject(
                "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('일반 사용자', '+821011111103', 'APPLE', 'non-staff-actor') RETURNING id",
                Long::class.java,
            )!!
            val memberId = jdbcTemplate.queryForObject(
                "INSERT INTO users (name, phone_number, oidc_provider, oidc_subject) VALUES ('회원', '+821011111104', 'APPLE', 'non-staff-reviewed-member') RETURNING id",
                Long::class.java,
            )!!
            jdbcTemplate.update(
                "INSERT INTO members (user_id, review_status, role, reviewed_by_user_id, reviewed_at) VALUES (?, 'APPROVED', 'PLAYER', ?, CURRENT_TIMESTAMP)",
                memberId,
                nonStaffActorId,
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
