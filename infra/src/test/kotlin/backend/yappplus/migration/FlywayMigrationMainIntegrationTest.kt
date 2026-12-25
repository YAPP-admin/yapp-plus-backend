package backend.yappplus.migration

import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.flywaydb.core.api.FlywayException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Timestamp
import java.time.Instant

internal class FlywayMigrationMainIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")

    beforeSpec {
        postgres.start()
    }

    afterSpec {
        postgres.stop()
    }

    test("MIGRATE 작업은 V24 데이터베이스의 pending migration을 최신 버전까지 적용하고 Google provider 제약을 검증한다") {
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

        flyway.info().current()?.version shouldBe flyway.info().all().mapNotNull { it.version }.maxOrNull()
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

    test("소모임 기간 이관은 개설 기수와 참여 대상을 구분하고 기존 주차를 보존한다") {
        PostgreSQLContainer("postgres:17-alpine").use { db ->
            db.start()
            val config = Flyway.configure().dataSource(db.jdbcUrl, db.username, db.password)
                .locations("classpath:db/migration")
            config.target(MigrationVersion.fromVersion("65")).load().migrate()
            val jdbc = JdbcTemplate(DriverManagerDataSource(db.jdbcUrl, db.username, db.password))
            jdbc.update("INSERT INTO users (id, name, phone_number, oidc_provider, oidc_subject) VALUES (1, '회원', '+821011110000', 'APPLE', 'legacy')")
            jdbc.update("""
                INSERT INTO generations (id, number, name, activity_started_at, activity_ended_at)
                VALUES (1, 28, '28기', '2025-01-01', '2025-12-31'), (2, 29, '29기', '2026-01-01', '2026-12-31')
            """.trimIndent())
            jdbc.update("""
                INSERT INTO gatherings (id, leader_user_id, title, subtitle, thumbnail_reference, capacity, created_at, recruitment_closes_at)
                VALUES (1, 1, '모임', '소개', 'cover', 2, '2025-12-31 15:00:00+00', '2026-12-19 06:00:00+00'),
                       (2, 1, '기수 미상', '소개', 'cover', 2, '2024-01-01 00:00:00+00', '2025-01-06 00:00:00+00')
            """.trimIndent())
            jdbc.update("INSERT INTO gathering_target_generations (gathering_id, generation_id) VALUES (1, 1)")
            jdbc.update("""
                INSERT INTO gathering_activity_posts (gathering_id, author_user_id, activity_week, created_at, photo_references)
                VALUES (1, 1, 1, '2026-12-19 07:00:00+00', ARRAY['cover'])
            """.trimIndent())
            config.target(MigrationVersion.LATEST).load().migrate()
            val row = jdbc.queryForMap("SELECT * FROM gatherings WHERE id=1")
            row["opening_generation_id"] shouldBe 2L
            row["activity_start_date"].toString() shouldBe "2026-12-19"
            row["activity_end_date"].toString() shouldBe "2027-03-21"
            jdbc.queryForMap("SELECT opening_generation_id FROM gatherings WHERE id=2")["opening_generation_id"] shouldBe null
            jdbc.queryForObject("SELECT activity_week FROM gathering_activity_posts WHERE gathering_id=1", Int::class.java) shouldBe 1
        }
    }

    test("개발 V62 복구는 V63이 먼저 적용된 이력에서 V62와 최신 마이그레이션을 적용하고 일반 검증을 통과한다") {
        PostgreSQLContainer("postgres:17-alpine").use { recoveryDb ->
            recoveryDb.start()
            val source = Path.of(checkNotNull(javaClass.getResource("/db/migration")).toURI())
            val v62 = "V62__create_gathering_target_generations.sql"
            val migrations = Files.createTempDirectory("flyway-v62-recovery")
            try {
                Files.list(source).use { paths ->
                    paths.filter { it.fileName.toString().endsWith(".sql") && it.fileName.toString() != v62 }
                        .forEach { Files.copy(it, migrations.resolve(it.fileName)) }
                }
                val config = Flyway.configure().dataSource(recoveryDb.jdbcUrl, recoveryDb.username, recoveryDb.password)
                    .locations("filesystem:$migrations")
                config.target(MigrationVersion.fromVersion("63")).load().migrate()
                Files.copy(source.resolve(v62), migrations.resolve(v62))

                val standard = config.target(MigrationVersion.LATEST).load()
                verifyDevV62State(standard, afterRecovery = false)
                shouldThrow<FlywayException> { executeFlywayOperation(standard, FlywayOperation.MIGRATE) }

                val recovery = config.outOfOrder(true).group(true).load()
                executeFlywayOperation(recovery, FlywayOperation.MIGRATE)
                executeFlywayOperation(standard, FlywayOperation.CHECK)
                verifyDevV62State(standard, afterRecovery = true)
                val recoveredVersion = checkNotNull(standard.info().current()?.version)
                recoveredVersion shouldBe standard.info().all().mapNotNull { it.version }.maxOrNull()
                check(recoveredVersion >= MigrationVersion.fromVersion("65"))
                shouldThrow<IllegalStateException> { verifyDevV62State(standard, afterRecovery = false) }
            } finally {
                migrations.toFile().deleteRecursively()
            }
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

            upgrade.info().current()?.version shouldBe upgrade.info().all().mapNotNull { it.version }.maxOrNull()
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

    test("V39는 기존 일반 알림을 보존하고 공지 수신자의 출처·중복·참조 제약을 적용한다") {
        val upgradePostgres = PostgreSQLContainer("postgres:17-alpine")
        upgradePostgres.start()
        try {
            val flyway = Flyway.configure().dataSource(upgradePostgres.jdbcUrl, upgradePostgres.username, upgradePostgres.password)
                .locations("classpath:db/migration").target(MigrationVersion.fromVersion("38")).load()
            flyway.migrate()
            val jdbc = JdbcTemplate(DriverManagerDataSource(upgradePostgres.jdbcUrl, upgradePostgres.username, upgradePostgres.password))
            val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('v39-staff',crypt('secret',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('V39 회원','+821099991001','APPLE','v39-user') RETURNING id", Long::class.java)!!
            val at = Timestamp.from(Instant.parse("2026-11-01T15:00:00Z"))
            val job = jdbc.queryForObject("""INSERT INTO notification_jobs(staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
                VALUES (?,'v39-general',?,'기존 내용','ALL_USERS','NO_DEVICES',?) RETURNING id""".trimIndent(), Long::class.java,
                staff, "a".repeat(64), at)!!
            val generalRecipient = jdbc.queryForObject("INSERT INTO notification_recipients(job_id,user_id,created_at) VALUES (?,?,?) RETURNING id",
                Long::class.java, job, user, at)!!
            val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
                VALUES (99124,'V39 기수','2026-01-01','2026-12-31') RETURNING id""".trimIndent(), Long::class.java)!!
            val post = jdbc.queryForObject("""INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at)
                VALUES (?,?,'SESSION','GROUP','ALL_USERS','과거 공지','본문',?,?,?) RETURNING id""".trimIndent(), Long::class.java,
                generation, staff, at, at, at)!!
            Flyway.configure().dataSource(upgradePostgres.jdbcUrl, upgradePostgres.username, upgradePostgres.password)
                .locations("classpath:db/migration").load().migrate()
            jdbc.queryForObject("SELECT job_id FROM notification_recipients WHERE id=?", Long::class.java, generalRecipient) shouldBe job
            jdbc.queryForObject("SELECT post_id FROM notification_recipients WHERE id=?", Long::class.java, generalRecipient) shouldBe null
            jdbc.queryForObject("SELECT COUNT(*) FROM notification_recipients WHERE post_id=?", Long::class.java, post) shouldBe 0
            jdbc.update("INSERT INTO notification_recipients(post_id,user_id,created_at,content_at_create) VALUES (?,?,?,'새 공지가 올라왔어요. 게시판을 확인해 주세요.')", post, user, at)
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("INSERT INTO notification_recipients(post_id,user_id,created_at,content_at_create) VALUES (?,?,?,'중복')", post, user, at)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("INSERT INTO notification_recipients(job_id,post_id,user_id,created_at,content_at_create) VALUES (?,?,?,?,'잘못된 출처')", job, post, user, at)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbc.update("INSERT INTO notification_recipients(post_id,user_id,created_at,content_at_create) VALUES (?,?,?,'잘못된 참조')", Long.MAX_VALUE, user, at)
            }
        } finally {
            upgradePostgres.stop()
        }
    }
})
