package backend.yappplus.migration

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger

internal class LegacyAttendanceReportDropIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    val nextDatabase = AtomicInteger()
    val oldTables = listOf(
        "attendance_report_history_items", "attendance_report_histories",
        "attendance_report_items", "attendance_reports",
    )

    beforeSpec { postgres.start() }
    afterSpec { postgres.stop() }

    fun database(): Pair<String, JdbcTemplate> {
        val name = "legacy_drop_${nextDatabase.incrementAndGet()}"
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        val url = "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(5432)}/$name"
        return url to JdbcTemplate(DriverManagerDataSource(url, postgres.username, postgres.password))
    }

    fun flyway(url: String, version: String? = null): Flyway = Flyway.configure()
        .dataSource(url, postgres.username, postgres.password)
        .locations("classpath:db/migration")
        .sqlMigrationSuffixes(".sql")
        .apply { if (version != null) target(MigrationVersion.fromVersion(version)) }
        .load()

    fun count(jdbc: JdbcTemplate, table: String): Int =
        jdbc.queryForObject("SELECT COUNT(*) FROM $table", Int::class.java)!!

    test("신규 데이터베이스는 V51에서 구형 네 테이블만 제거하고 현행 출결 테이블을 유지한다") {
        val (url, jdbc) = database()
        flyway(url).migrate()
        oldTables.forEach { jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe null }
        listOf("attendance_report_submissions", "attendance_records", "attendance_event_log").forEach {
            jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe it
        }
        flyway(url).validate()
    }

    test("V48의 현행 보고와 출결 기록은 V51 업그레이드 후에도 그대로 남는다") {
        val (url, jdbc) = database()
        flyway(url, "48").migrate()
        val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99191,'제거 검증','2600-01-01','2600-12-31') RETURNING id", Long::class.java)!!
        val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증', '+821019100001','GOOGLE','drop-upgrade') RETURNING id", Long::class.java)!!
        val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
        val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'현행 세션','TEAM',now(),now()+interval '1 hour') RETURNING id", Long::class.java, generation)!!
        val submission = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason) VALUES (?,?,?,'LATE','보존') RETURNING id", Long::class.java, generation, session, membership)!!
        val record = jdbc.queryForObject("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status) VALUES (?,?,?,'UNDECIDED') RETURNING id", Long::class.java, generation, session, membership)!!
        jdbc.update("INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,legacy,report_submission_id) VALUES (?,?,?,'REPORT_SUBMITTED',now(),false,?)", generation, session, membership, submission)

        flyway(url).migrate()

        oldTables.forEach { jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe null }
        jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE id=?", Int::class.java, submission) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE id=?", Int::class.java, record) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM attendance_event_log WHERE report_submission_id=?", Int::class.java, submission) shouldBe 1
    }

    test("V48에서 적용한 구 dev repeatable은 V51 뒤 새 FK 규약으로 재적용되고 현행 보고를 보존한다") {
        val (url, jdbc) = database()
        val migrationResource = checkNotNull(LegacyAttendanceReportDropIntegrationTest::class.java.classLoader.getResource("db/migration"))
        val migrationDirectory = Files.createTempDirectory("legacy-report-upgrade-")
        try {
            Files.list(Path.of(migrationResource.toURI())).use { files ->
                files.filter { Files.isRegularFile(it) && (it.fileName.toString().endsWith(".sql") || it.fileName.toString().endsWith(".devsql")) }
                    .forEach { Files.copy(it, migrationDirectory.resolve(it.fileName), StandardCopyOption.REPLACE_EXISTING) }
            }
            val repeatable = migrationDirectory.resolve("R__dev_test_user_personal_cascade.devsql")
            Files.copy(
                Path.of(checkNotNull(LegacyAttendanceReportDropIntegrationTest::class.java.classLoader.getResource("dev_personal_cascade_v48.devsql")).toURI()),
                repeatable,
                StandardCopyOption.REPLACE_EXISTING,
            )
            fun dev(version: String? = null): Flyway = Flyway.configure()
                .dataSource(url, postgres.username, postgres.password)
                .locations("filesystem:${migrationDirectory.toAbsolutePath()}")
                .sqlMigrationSuffixes(".sql", ".devsql")
                .apply { if (version != null) target(MigrationVersion.fromVersion(version)) }
                .load()
            dev("48").migrate()
            jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql'", Int::class.java) shouldBe 1
            jdbc.queryForObject("SELECT confdeltype::text FROM pg_constraint WHERE conname='fk_attendance_reports_membership'", String::class.java) shouldBe "c"
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99193,'dev 전환 검증','2600-01-01','2600-12-31') RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증', '+821019100003','GOOGLE','drop-dev-upgrade') RETURNING id", Long::class.java)!!
            val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
            val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'dev 세션','TEAM',now(),now()+interval '1 hour') RETURNING id", Long::class.java, generation)!!
            val submission = jdbc.queryForObject("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,reason) VALUES (?,?,?,'LATE','보존') RETURNING id", Long::class.java, generation, session, membership)!!

            Files.copy(Path.of(migrationResource.toURI()).resolve(repeatable.fileName), repeatable, StandardCopyOption.REPLACE_EXISTING)
            val upgraded = dev()
            upgraded.migrate()
            upgraded.validate()
            upgraded.migrate()
            upgraded.validate()
            DriverManager.getConnection(url, postgres.username, postgres.password).use(::verifyDevCascadeActions)
            jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql'", Int::class.java) shouldBe 2
            jdbc.queryForObject("SELECT COUNT(DISTINCT checksum) FROM flyway_schema_history WHERE script LIKE '%.devsql'", Int::class.java) shouldBe 2
            oldTables.forEach { jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe null }
            jdbc.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE id=?", Int::class.java, submission) shouldBe 1
        } finally {
            migrationDirectory.toFile().deleteRecursively()
        }
    }

    test("예상 밖 외부 FK가 마지막 구형 테이블을 참조하면 앞선 DROP까지 롤백한다") {
        val (url, jdbc) = database()
        flyway(url, "48").migrate()
        jdbc.execute("CREATE TABLE unexpected_legacy_reference (id bigint PRIMARY KEY, report_id bigint REFERENCES attendance_reports(id))")

        shouldThrow<FlywayException> { flyway(url).migrate() }

        oldTables.forEach { jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe it }
        jdbc.queryForObject("SELECT to_regclass('public.unexpected_legacy_reference')", String::class.java) shouldBe "unexpected_legacy_reference"
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='51' AND success", Int::class.java) shouldBe 0
    }

    oldTables.forEach { nonempty ->
        test("V48의 $nonempty 에 자료가 있으면 V51이 원자적으로 중단되고 네 테이블을 보존한다") {
            val (url, jdbc) = database()
            flyway(url, "48").migrate()
            val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (99192,'보존 검증','2600-01-01','2600-12-31') RETURNING id", Long::class.java)!!
            val user = jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증', '+821019100002','GOOGLE','drop-guard') RETURNING id", Long::class.java)!!
            val membership = jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',now(),now()) RETURNING id", Long::class.java, user, generation)!!
            val report = jdbc.queryForObject("INSERT INTO attendance_reports(generation_id,membership_id,reporting_week_start,resolution_status,submitted_at) VALUES (?,?,DATE '2600-01-01','PENDING',now()) RETURNING id", Long::class.java, generation, membership)!!
            if (nonempty == "attendance_report_items") jdbc.update("INSERT INTO attendance_report_items(attendance_report_id,report_type,reason) VALUES (?,'LATE','보존')", report)
            if (nonempty == "attendance_report_histories" || nonempty == "attendance_report_history_items") {
                val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('drop-guard',crypt('test',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
                val history = jdbc.queryForObject("INSERT INTO attendance_report_histories(attendance_report_id,generation_id,resolution_status,change_reason,changed_by_staff_id,changed_at) VALUES (?,?,'PENDING','보존',?,now()) RETURNING id", Long::class.java, report, generation, staff)!!
                if (nonempty == "attendance_report_history_items") jdbc.update("INSERT INTO attendance_report_history_items(attendance_report_history_id,report_type,reason) VALUES (?,'LATE','보존')", history)
            }
            val before = oldTables.associateWith { count(jdbc, it) }

            shouldThrow<FlywayException> { flyway(url).migrate() }

            oldTables.forEach {
                jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe it
                count(jdbc, it) shouldBe before[it]
            }
            jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='51' AND success", Int::class.java) shouldBe 0
        }
    }

    test("다른 트랜잭션이 구형 테이블을 점유하면 5초 안에 V51이 실패하고 스키마를 보존한다") {
        val (url, jdbc) = database()
        flyway(url, "48").migrate()
        DriverManager.getConnection(url, postgres.username, postgres.password).use { blocker ->
            blocker.autoCommit = false
            blocker.createStatement().use { it.execute("LOCK TABLE public.attendance_report_history_items IN ACCESS EXCLUSIVE MODE") }
            try {
                val started = System.nanoTime()
                shouldThrow<FlywayException> { flyway(url).migrate() }
                val elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0
                (elapsedSeconds >= 4.0) shouldBe true
                (elapsedSeconds < 10.0) shouldBe true
            } finally {
                blocker.rollback()
            }
        }
        oldTables.forEach { jdbc.queryForObject("SELECT to_regclass(?)", String::class.java, "public.$it") shouldBe it }
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='51' AND success", Int::class.java) shouldBe 0
    }
})
