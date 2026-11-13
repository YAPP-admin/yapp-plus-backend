package backend.yappplus.session.persistence

import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import backend.yappplus.session.application.CurrentGenerationSessionsQueryPort
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.math.BigDecimal
import javax.sql.DataSource

@SpringBootTest(
    classes = [CurrentWeekSessionQueryAdapterIntegrationTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
internal class CurrentWeekSessionQueryAdapterIntegrationTest @Autowired constructor(
    private val port: CurrentWeekSessionQueryPort,
    private val currentGenerationPort: CurrentGenerationSessionsQueryPort,
    private val jdbcTemplate: JdbcTemplate,
    private val dataSource: DataSource,
) : BehaviorSpec({
    given("KST 기준 현재 활동 기수와 이번 주 토요일 세션") {
        val userId = insertUser(jdbcTemplate, "current-week-user")
        val generationId = insertGeneration(jdbcTemplate, 331, LocalDate.of(2026, 10, 18), LocalDate.of(2026, 10, 24))
        val otherGenerationId = insertGeneration(jdbcTemplate, 332, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 6, 30))
        insertMembership(jdbcTemplate, userId, generationId, MembershipStatus.PLAYER)
        val targetSessionId = insertSession(
            jdbcTemplate,
            generationId,
            "이번 주 세션",
            Instant.parse("2026-10-24T05:00:00Z"),
            Instant.parse("2026-10-24T09:00:00Z"),
        )
        jdbcTemplate.update(
            """UPDATE sessions SET location_road_address = ?, location_latitude = ?,
               location_longitude = ?, location_detail_address = ? WHERE id = ?""",
            "도로명주소", BigDecimal("37.1234568"), BigDecimal("127.1234568"), "2층", targetSessionId,
        )
        insertSession(
            jdbcTemplate,
            generationId,
            "다른 날짜 세션",
            Instant.parse("2026-10-25T05:00:00Z"),
            Instant.parse("2026-10-25T09:00:00Z"),
        )
        insertSession(
            jdbcTemplate,
            generationId,
            "삭제 세션",
            Instant.parse("2026-10-23T16:00:00Z"),
            Instant.parse("2026-10-23T17:00:00Z"),
            deleted = true,
        )

        then("Generation 활동 시작일과 종료일을 inclusive하게 조회한다") {
            port.findActiveGenerationIds(LocalDate.of(2026, 10, 18)) shouldContainExactly listOf(GenerationId(generationId))
            port.findActiveGenerationIds(LocalDate.of(2026, 10, 24)) shouldContainExactly listOf(GenerationId(generationId))
            port.findActiveGenerationIds(LocalDate.of(2026, 10, 25)) shouldBe emptyList()
        }

        then("KST 토요일 UTC 범위의 active 세션만 조회한다") {
            val sessions = port.findActiveSessions(
                GenerationId(generationId),
                Instant.parse("2026-10-23T15:00:00Z"),
                Instant.parse("2026-10-24T15:00:00Z"),
            )
            sessions.map { it.id?.value } shouldContainExactly listOf(targetSessionId)
            sessions.single().location?.roadAddress shouldBe "도로명주소"
            sessions.single().location?.latitude shouldBe BigDecimal("37.1234568")
        }

        then("현재 기수의 active 전체 세션을 시작 시각 순서로 조회한다") {
            currentGenerationPort.findActiveGenerations(LocalDate.of(2026, 10, 18)).single().number shouldBe 331
            currentGenerationPort.findActiveSessions(GenerationId(generationId)).map { it.name } shouldContainExactly
                listOf("이번 주 세션", "다른 날짜 세션")
            currentGenerationPort.findActiveSessions(GenerationId(generationId)).first().location?.detailAddress shouldBe "2층"
            currentGenerationPort.findActiveSessions(GenerationId(generationId)).last().location?.roadAddress shouldBe null
        }

        then("현재 Generation의 Membership 상태를 조회한다") {
            port.findMembershipStatus(UserId(userId), GenerationId(generationId)) shouldBe MembershipStatus.PLAYER
            port.findMembershipStatus(UserId(userId), GenerationId(otherGenerationId)) shouldBe null
        }
    }

    given("토요일 세션 단일성 제약") {
        val generationId = insertGeneration(jdbcTemplate, 333, LocalDate.of(2028, 1, 1), LocalDate.of(2028, 6, 30))
        val otherGenerationId = insertGeneration(jdbcTemplate, 334, LocalDate.of(2028, 7, 1), LocalDate.of(2028, 12, 31))
        insertSession(
            jdbcTemplate,
            generationId,
            "첫 토요일 세션",
            Instant.parse("2026-10-24T05:00:00Z"),
            Instant.parse("2026-10-24T09:00:00Z"),
        )

        then("같은 Generation의 같은 KST 토요일 active 세션을 거부한다") {
            shouldThrow<DataIntegrityViolationException> {
                insertSession(
                    jdbcTemplate,
                    generationId,
                    "중복 토요일 세션",
                    Instant.parse("2026-10-24T06:00:00Z"),
                    Instant.parse("2026-10-24T10:00:00Z"),
                )
            }
        }

        then("다른 Generation과 다른 토요일 및 토요일이 아닌 날짜는 허용한다") {
            insertSession(
                jdbcTemplate,
                otherGenerationId,
                "다른 기수 세션",
                Instant.parse("2026-10-24T06:00:00Z"),
                Instant.parse("2026-10-24T10:00:00Z"),
            )
            insertSession(
                jdbcTemplate,
                generationId,
                "다른 토요일 세션",
                Instant.parse("2026-10-31T06:00:00Z"),
                Instant.parse("2026-10-31T10:00:00Z"),
            )
            insertSession(
                jdbcTemplate,
                generationId,
                "일요일 세션 1",
                Instant.parse("2026-10-25T05:00:00Z"),
                Instant.parse("2026-10-25T06:00:00Z"),
            )
            insertSession(
                jdbcTemplate,
                generationId,
                "일요일 세션 2",
                Instant.parse("2026-10-25T07:00:00Z"),
                Instant.parse("2026-10-25T08:00:00Z"),
            )
        }

        then("기존 토요일 세션이 soft delete되면 같은 날짜에 다시 등록할 수 있다") {
            jdbcTemplate.update(
                "UPDATE sessions SET deleted_at = CURRENT_TIMESTAMP WHERE generation_id = ? AND name = ?",
                generationId,
                "첫 토요일 세션",
            )
            insertSession(
                jdbcTemplate,
                generationId,
                "재등록 토요일 세션",
                Instant.parse("2026-10-24T06:00:00Z"),
                Instant.parse("2026-10-24T10:00:00Z"),
            )
        }
    }

    given("V18까지 적용된 별도 schema에 기존 토요일 중복 데이터가 있는 경우") {
        val schema = "v19_rollback_test"
        jdbcTemplate.execute("CREATE SCHEMA $schema")
        Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .defaultSchema(schema)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("18"))
            .load()
            .migrate()
        val generationId = jdbcTemplate.queryForObject(
            """
            INSERT INTO $schema.generations (number, name, activity_started_at, activity_ended_at)
            VALUES (399, '399기', DATE '2026-10-01', DATE '2027-03-31')
            RETURNING id
            """.trimIndent(),
            Long::class.java,
        )!!
        repeat(2) { index ->
            jdbcTemplate.update(
                """
                INSERT INTO $schema.sessions (
                    generation_id, name, session_type, starts_at, ends_at, location_name, location_url
                ) VALUES (?, ?, 'OFFLINE', ?, ?, '장소', NULL)
                """.trimIndent(),
                generationId,
                "중복 세션 $index",
                Timestamp.from(Instant.parse("2026-10-24T0${5 + index}:00:00Z")),
                Timestamp.from(Instant.parse("2026-10-24T0${7 + index}:00:00Z")),
            )
        }

        then("V19 전체가 rollback되어 unique index가 남지 않는다") {
            shouldThrow<FlywayException> {
                Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate()
            }
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = ?
                  AND indexname = 'uk_sessions_active_generation_saturday_date'
                """.trimIndent(),
                Int::class.java,
                schema,
            ) shouldBe 0
        }
    }

    given("V19까지 적용된 schema에 기존 세션 데이터가 있는 경우") {
        val schema = "v20_session_conversion_test"
        jdbcTemplate.execute("CREATE SCHEMA $schema")
        val flyway = Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .defaultSchema(schema)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("19"))
            .load()
        flyway.migrate()
        val generationId = jdbcTemplate.queryForObject(
            """
            INSERT INTO $schema.generations (number, name, activity_started_at, activity_ended_at)
            VALUES (401, '401기', DATE '2026-10-01', DATE '2027-03-31')
            RETURNING id
            """.trimIndent(),
            Long::class.java,
        )!!
        jdbcTemplate.update(
            """
            INSERT INTO $schema.sessions
                (generation_id, name, session_type, starts_at, ends_at, location_name, location_url)
            VALUES
                (?, '정규 세션', 'OFFLINE', TIMESTAMPTZ '2026-10-17 14:00:00+09',
                 TIMESTAMPTZ '2026-10-17 18:00:00+09', 'DMC', NULL),
                (?, '팀 세션', 'TEAM', TIMESTAMPTZ '2026-10-18 14:00:00+09',
                 TIMESTAMPTZ '2026-10-18 18:00:00+09', '정리 대상 장소', 'https://example.com')
            """.trimIndent(),
            generationId,
            generationId,
        )

        then("V20이 OFFLINE을 REGULAR로 바꾸고 TEAM 장소를 null로 정규화한다") {
            Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate()

            jdbcTemplate.queryForList(
                "SELECT session_type FROM $schema.sessions ORDER BY id",
                String::class.java,
            ) shouldContainExactly listOf("REGULAR", "TEAM")
            jdbcTemplate.queryForObject(
                "SELECT location_name IS NULL AND location_url IS NULL FROM $schema.sessions WHERE session_type = 'TEAM'",
                Boolean::class.java,
            ) shouldBe true
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update(
                    """
                    INSERT INTO $schema.sessions
                        (generation_id, name, session_type, starts_at, ends_at, location_name, location_url)
                    VALUES (?, '장소 없는 정규 세션', 'REGULAR', TIMESTAMPTZ '2026-10-19 14:00:00+09',
                            TIMESTAMPTZ '2026-10-19 18:00:00+09', NULL, NULL)
                    """.trimIndent(),
                    generationId,
                )
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update(
                    """
                    INSERT INTO $schema.generations (number, name, activity_started_at, activity_ended_at)
                    VALUES (404, '404기', DATE '2027-03-31', DATE '2027-09-30')
                    """.trimIndent(),
                )
            }
        }
    }

    given("V19 schema에 활동 기간이 겹치는 Generation이 있는 경우") {
        val schema = "v20_overlap_rollback_test"
        jdbcTemplate.execute("CREATE SCHEMA $schema")
        Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .defaultSchema(schema)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("19"))
            .load()
            .migrate()
        jdbcTemplate.update(
            """
            INSERT INTO $schema.generations (number, name, activity_started_at, activity_ended_at)
            VALUES
                (402, '402기', DATE '2026-01-01', DATE '2026-06-30'),
                (403, '403기', DATE '2026-06-30', DATE '2026-12-31')
            """.trimIndent(),
        )

        then("V20 전체를 rollback하고 exclusion constraint를 남기지 않는다") {
            shouldThrow<FlywayException> {
                Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate()
            }
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM pg_constraint
                WHERE conname = 'ex_generations_activity_period_overlap'
                  AND connamespace = (SELECT oid FROM pg_namespace WHERE nspname = ?)
                """.trimIndent(),
                Int::class.java,
                schema,
            ) shouldBe 0
        }
    }

    given("V20 후반 constraint 추가가 실패하는 경우") {
        val schema = "v20_late_failure_rollback_test"
        jdbcTemplate.execute("CREATE SCHEMA $schema")
        Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .defaultSchema(schema)
            .locations("classpath:db/migration")
            .target(MigrationVersion.fromVersion("19"))
            .load()
            .migrate()
        val generationId = jdbcTemplate.queryForObject(
            """
            INSERT INTO $schema.generations (number, name, activity_started_at, activity_ended_at)
            VALUES (405, '405기', DATE '2028-01-01', DATE '2028-12-31')
            RETURNING id
            """.trimIndent(),
            Long::class.java,
        )!!
        jdbcTemplate.update(
            """
            INSERT INTO $schema.sessions
                (generation_id, name, session_type, starts_at, ends_at, location_name, location_url)
            VALUES (?, '정규 세션', 'OFFLINE', TIMESTAMPTZ '2028-10-17 14:00:00+09',
                    TIMESTAMPTZ '2028-10-17 18:00:00+09', 'DMC', NULL)
            """.trimIndent(),
            generationId,
        )
        jdbcTemplate.execute(
            "ALTER TABLE $schema.generations " +
                "ADD CONSTRAINT ex_generations_activity_period_overlap CHECK (TRUE)",
        )

        then("앞선 type 변경과 nullable DDL까지 transaction rollback한다") {
            shouldThrow<FlywayException> {
                Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate()
            }
            jdbcTemplate.queryForObject(
                "SELECT session_type FROM $schema.sessions",
                String::class.java,
            ) shouldBe "OFFLINE"
            jdbcTemplate.queryForObject(
                """
                SELECT attnotnull
                FROM pg_attribute
                WHERE attrelid = '$schema.sessions'::regclass
                  AND attname = 'location_name'
                """.trimIndent(),
                Boolean::class.java,
            ) shouldBe true
            jdbcTemplate.queryForObject(
                """
                SELECT pg_get_constraintdef(oid)
                FROM pg_constraint
                WHERE conrelid = '$schema.sessions'::regclass
                  AND conname = 'ck_sessions_type'
                """.trimIndent(),
                String::class.java,
            )?.contains("OFFLINE") shouldBe true
        }
    }
})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(JdbcCurrentWeekSessionQueryAdapter::class)
internal class CurrentWeekSessionQueryAdapterIntegrationTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertUser(jdbcTemplate: JdbcTemplate, suffix: String): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
    VALUES (?, ?, 'KAKAO', ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    "조회 사용자",
    "+8210${suffix.hashCode().toUInt().toString().takeLast(8).padStart(8, '0')}",
    suffix,
)!!

private fun insertMembership(
    jdbcTemplate: JdbcTemplate,
    userId: Long,
    generationId: Long,
    status: MembershipStatus,
) {
    jdbcTemplate.update(
        """
        INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at)
        VALUES (?, ?, 'PLAYER', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        """.trimIndent(),
        userId,
        generationId,
        status.name,
    )
}

private fun insertGeneration(
    jdbcTemplate: JdbcTemplate,
    number: Int,
    startedAt: LocalDate,
    endedAt: LocalDate,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
    startedAt,
    endedAt,
)!!

private fun insertSession(
    jdbcTemplate: JdbcTemplate,
    generationId: Long,
    name: String,
    startsAt: Instant,
    endsAt: Instant,
    deleted: Boolean = false,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO sessions (
        generation_id, name, session_type, starts_at, ends_at, location_name, location_url, deleted_at
    ) VALUES (?, ?, 'REGULAR', ?, ?, 'DMC 첨단산업센터', NULL, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    generationId,
    name,
    Timestamp.from(startsAt),
    Timestamp.from(endsAt),
    Timestamp.from(endsAt).takeIf { deleted },
)!!
