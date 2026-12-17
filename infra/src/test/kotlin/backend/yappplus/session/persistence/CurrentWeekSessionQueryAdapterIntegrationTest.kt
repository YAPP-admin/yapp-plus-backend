package backend.yappplus.session.persistence

import backend.yappplus.session.SessionId
import backend.yappplus.attendance.AttendancePresenceStatus
import backend.yappplus.session.application.CurrentWeekAttendanceSnapshot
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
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
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    fun rollback(action: () -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { status ->
        try { action() } finally { status.setRollbackOnly() }
    }
    given("요일과 주차가 다른 미래 세션 후보") {
        then("현재 기수 비삭제 세션만 시작 시각과 ID 오름차순으로 한 건 조회한다") {
            rollback {
                val gen = insertGeneration(jdbcTemplate, 17301, LocalDate.of(2026, 11, 1), LocalDate.of(2027, 3, 1))
                val other = insertGeneration(jdbcTemplate, 17302, LocalDate.of(2027, 4, 1), LocalDate.of(2027, 10, 1))
                val now = Instant.parse("2026-11-25T11:30:00Z")
                insertSession(jdbcTemplate, gen, "과거", now.minusSeconds(3600), now.minusSeconds(1800))
                insertSession(jdbcTemplate, other, "다른 기수", now.plusSeconds(1), now.plusSeconds(3600))
                insertSession(jdbcTemplate, gen, "삭제", now.plusSeconds(2), now.plusSeconds(3600), deleted = true)
                val start = Instant.parse("2026-12-01T10:00:00Z")
                val first = insertSession(jdbcTemplate, gen, "가장 가까운 미래", start, start.plusSeconds(3600))
                insertSession(jdbcTemplate, gen, "동일 시각 큰 ID", start, start.plusSeconds(7200))
                insertSession(jdbcTemplate, gen, "먼 미래", start.plusSeconds(86400), start.plusSeconds(90000))
                jdbcTemplate.update("""UPDATE sessions SET session_type='TEAM',location_name=NULL,location_url=NULL
                    WHERE id=?""", first)
                val selected = port.findNextSession(GenerationId(gen), now)!!
                selected.id?.value shouldBe first
                selected.type shouldBe backend.yappplus.session.SessionType.TEAM
                selected.location shouldBe null
                port.findNextSession(GenerationId(gen), start.plusSeconds(90001)) shouldBe null
            }
        }
        then("정확한 시작 경계를 포함하고 장소와 좌표를 복원한다") {
            rollback {
                val gen = insertGeneration(jdbcTemplate, 17303, LocalDate.of(2026, 11, 1), LocalDate.of(2027, 3, 1))
                val now = Instant.parse("2026-11-25T11:30:00Z")
                val id = insertSession(jdbcTemplate, gen, "정각", now, now.plusSeconds(3600))
                jdbcTemplate.update("""UPDATE sessions SET location_road_address='도로명',location_latitude=37.1234567,
                    location_longitude=127.1234567,location_detail_address='2층' WHERE id=?""", id)
                val selected = port.findNextSession(GenerationId(gen), now)!!
                selected.id?.value shouldBe id
                selected.location?.roadAddress shouldBe "도로명"
                selected.location?.latitude shouldBe BigDecimal("37.1234567")
                selected.location?.longitude shouldBe BigDecimal("127.1234567")
                selected.location?.detailAddress shouldBe "2층"
                port.findNextSession(GenerationId(gen), now.plusNanos(1000)) shouldBe null
            }
        }
    }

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
        val otherSessionId = insertSession(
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
            port.findAttendance(UserId(userId), GenerationId(generationId), SessionId(targetSessionId)) shouldBe
                CurrentWeekAttendanceSnapshot(MembershipStatus.PLAYER, false)
            port.findAttendance(UserId(userId), GenerationId(otherGenerationId), SessionId(targetSessionId)) shouldBe
                CurrentWeekAttendanceSnapshot(null, false)
        }

        fun memberId(user: Long = userId, generation: Long = generationId): Long = jdbcTemplate.queryForObject(
            "SELECT id FROM memberships WHERE user_id = ? AND generation_id = ?", Long::class.java, user, generation,
        )!!
        val checkedInAt = Instant.parse("2026-10-24T05:01:00Z")
        fun insertRecord(member: Long = memberId(), generation: Long = generationId, session: Long = targetSessionId,
                         status: String = "PRESENT", method: String = "CODE") {
            jdbcTemplate.update(
                "INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method) VALUES (?, ?, ?, ?, ?, ?)",
                generation, session, member, status, Timestamp.from(checkedInAt), method,
            )
        }
        fun current() = port.findAttendance(UserId(userId), GenerationId(generationId), SessionId(targetSessionId))

        val presentSnapshot = CurrentWeekAttendanceSnapshot(
            MembershipStatus.PLAYER, true, presenceStatus = AttendancePresenceStatus.PRESENT, checkedInAt = checkedInAt,
        )

        listOf("PRESENT", "LATE_ONE_HOUR", "LATE_THREE_HOUR", "EARLY_LEAVE", "ABSENT").forEach { status ->
            then("현재 인증 시각이 있으면 $status 판정과 관계없이 체크인 완료를 조회한다") {
                rollback {
                    insertRecord(status = status)
                    current() shouldBe presentSnapshot.copy(presenceStatus = AttendancePresenceStatus.valueOf(status))
                }
            }
        }

        then("다른 사용자 기수 세션의 인증 기록을 본인의 해당 세션 기록으로 혼동하지 않는다") {
            rollback {
                val otherUser = insertUser(jdbcTemplate, "checked-in-other-user")
                insertMembership(jdbcTemplate, otherUser, generationId, MembershipStatus.PLAYER)
                insertRecord(member = memberId(otherUser))
                insertRecord(session = otherSessionId)
                insertMembership(jdbcTemplate, userId, otherGenerationId, MembershipStatus.PLAYER)
                val otherGenerationSession = insertSession(jdbcTemplate, otherGenerationId, "다른 기수 인증",
                    Instant.parse("2027-01-09T05:00:00Z"), Instant.parse("2027-01-09T09:00:00Z"))
                insertRecord(member = memberId(userId, otherGenerationId), generation = otherGenerationId, session = otherGenerationSession)
                current() shouldBe CurrentWeekAttendanceSnapshot(MembershipStatus.PLAYER, false)
                insertRecord()
                current() shouldBe presentSnapshot
            }
        }

        then("TEAM도 현재 체크인이 없으면 미완료이고 승인된 TEAM 체크인은 완료로 조회한다") {
            rollback {
                jdbcTemplate.update("""UPDATE sessions SET session_type = 'TEAM', location_name = NULL, location_url = NULL,
                    location_road_address = NULL, location_latitude = NULL, location_longitude = NULL, location_detail_address = NULL WHERE id = ?""", targetSessionId)
                current() shouldBe CurrentWeekAttendanceSnapshot(MembershipStatus.PLAYER, false)
                insertRecord(method = "TEAM")
                current() shouldBe presentSnapshot
            }
        }

        then("현재 회원 상태와 운영진이 제거한 현재 체크인 시각을 함께 반영한다") {
            rollback {
                insertRecord(method = "STAFF")
                jdbcTemplate.update("UPDATE memberships SET status = 'OB' WHERE id = ?", memberId())
                current() shouldBe presentSnapshot.copy(membershipStatus = MembershipStatus.OB)
                jdbcTemplate.update("UPDATE attendance_records SET presence_status = 'ABSENT', checked_in_at = NULL, verification_method = NULL WHERE membership_id = ? AND session_id = ?",
                    memberId(), targetSessionId)
                current() shouldBe CurrentWeekAttendanceSnapshot(MembershipStatus.OB, false, presenceStatus = AttendancePresenceStatus.ABSENT)
            }
        }

        fun photo(member: Long = memberId(), generation: Long = generationId, session: Long = targetSessionId,
                  selected: Boolean = true, finalSubmitted: Boolean = true, state: String = "PENDING"): Long? {
            jdbcTemplate.update("""UPDATE sessions SET session_type = 'TEAM', location_name = NULL, location_url = NULL,
                location_road_address = NULL, location_latitude = NULL, location_longitude = NULL, location_detail_address = NULL WHERE id = ?""", session)
            val team = jdbcTemplate.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, ?) RETURNING id", Long::class.java,
                generation, "조회 사진팀-${java.util.UUID.randomUUID()}")!!
            jdbcTemplate.update("UPDATE memberships SET team_id = ? WHERE id = ?", team, member)
            val submitted = jdbcTemplate.queryForObject("SELECT starts_at FROM sessions WHERE id = ?", Timestamp::class.java, session)!!.toInstant().plusSeconds(60)
            val key = "query-test-${java.util.UUID.randomUUID()}"
            val upload = jdbcTemplate.queryForObject("""INSERT INTO team_attendance_photo_uploads(generation_id, session_id, team_id,
                uploader_membership_id, image_key, content_type, size_bytes, checksum_sha256, presigned_at, expires_at, submitted_at)
                VALUES (?, ?, ?, ?, ?, 'image/png', 1, ?, ?, ?, ?) RETURNING id""", Long::class.java,
                generation, session, team, member, key, "b".repeat(64), Timestamp.from(submitted.minusSeconds(60)),
                Timestamp.from(submitted.plusSeconds(300)), Timestamp.from(submitted).takeIf { finalSubmitted })!!
            if (!finalSubmitted) return null
            val id = jdbcTemplate.queryForObject("""INSERT INTO team_attendance_photos(upload_id, generation_id, session_id, team_id,
                uploader_membership_id, image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at, status)
                VALUES (?, ?, ?, ?, ?, ?, 'test-version', 'image/png', 1, ?, ?, ?, ?) RETURNING id""", Long::class.java,
                upload, generation, session, team, member, key, "b".repeat(64), Timestamp.from(submitted.minusSeconds(1)), Timestamp.from(submitted), state)!!
            jdbcTemplate.update("INSERT INTO team_attendance_photo_members(photo_id, membership_id, user_name, selected) VALUES (?, ?, '조회 팀원', ?)", id, member, selected)
            return id
        }

        then("업로드 예약만으로는 심사 대기가 아니며 최종 제출 후에만 대기를 조회한다") {
            rollback {
                photo(finalSubmitted = false)
                current().pendingTeamApproval shouldBe false
                photo()
                current().pendingTeamApproval shouldBe true
            }
        }

        then("제출 당시 팀원이면 참석 선택 여부와 무관하게 대기를 조회한다") {
            rollback {
                val id = photo(selected = false)!!
                current().pendingTeamApproval shouldBe true
                jdbcTemplate.update("UPDATE team_attendance_photo_members SET selected = TRUE WHERE photo_id = ?", id)
                current().pendingTeamApproval shouldBe true
            }
        }

        listOf("REJECTED", "REPLACED", "APPROVED").forEach { state ->
            then("$state 사진은 현재 심사 대기 근거가 아니다") {
                rollback {
                    photo(state = state)
                    current().pendingTeamApproval shouldBe false
                }
            }
        }

        then("삭제된 PENDING 사진은 대기로 조회하지 않는다") {
            rollback {
                val id = photo()!!
                jdbcTemplate.update("UPDATE team_attendance_photos SET deleted_at = now() WHERE id = ?", id)
                current().pendingTeamApproval shouldBe false
            }
        }

        then("다른 사용자의 선택된 PENDING 사진은 본인 대기로 혼동하지 않는다") {
            rollback {
                val other = insertUser(jdbcTemplate, "pending-query-other")
                insertMembership(jdbcTemplate, other, generationId, MembershipStatus.PLAYER)
                photo(member = memberId(other))
                current().pendingTeamApproval shouldBe false
                photo()
                current().pendingTeamApproval shouldBe true
            }
        }

        then("본인이 선택되어도 다른 세션의 사진이면 현재 세션 대기가 아니다") {
            rollback {
                photo(session = otherSessionId)
                current().pendingTeamApproval shouldBe false
                photo()
                current().pendingTeamApproval shouldBe true
            }
        }

        then("본인이 선택되어도 다른 기수 소속의 사진이면 현재 기수 대기가 아니다") {
            rollback {
                insertMembership(jdbcTemplate, userId, otherGenerationId, MembershipStatus.PLAYER)
                val otherSession = insertSession(jdbcTemplate, otherGenerationId, "다른 기수 사진",
                    Instant.parse("2027-01-09T05:00:00Z"), Instant.parse("2027-01-09T09:00:00Z"))
                photo(member = memberId(userId, otherGenerationId), generation = otherGenerationId, session = otherSession)
                current().pendingTeamApproval shouldBe false
                photo()
                current().pendingTeamApproval shouldBe true
            }
        }

        then("제출 뒤 팀이 바뀌어도 아직 심사 중인 제출 명단의 선택 여부를 유지한다") {
            rollback {
                photo()
                val otherTeam = jdbcTemplate.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '이동 팀') RETURNING id", Long::class.java, generationId)!!
                jdbcTemplate.update("UPDATE memberships SET team_id = ? WHERE id = ?", otherTeam, memberId())
                current().pendingTeamApproval shouldBe true
            }
        }

        then("현재 개인 STAFF 정정이 있으면 사진 PENDING보다 우선해 대기 flag를 제거한다") {
            rollback {
                photo()
                current().pendingTeamApproval shouldBe true
                jdbcTemplate.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, staff_override_status)
                    VALUES (?, ?, ?, 'ABSENT', 'ABSENT')""", generationId, targetSessionId, memberId())
                current().pendingTeamApproval shouldBe false
            }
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
