package backend.yappplus.session

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.AttendanceHistoryQueryPort
import backend.yappplus.attendance.application.AttendanceHistoryService
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, CurrentWeekSessionFixedClockConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class CurrentWeekSessionAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val jdbcTemplate: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    fun rollback(action: () -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { status ->
        try { action() } finally { status.setRollbackOnly() }
    }
    var currentGenerationId = 0L
    var currentSessionId = 0L

    beforeSpec {
        currentGenerationId = insertGeneration(jdbcTemplate, 3301, "2026-10-01", "2027-03-31")
        currentSessionId = insertSaturdaySession(jdbcTemplate, currentGenerationId)
        jdbcTemplate.update(
            """UPDATE sessions SET location_road_address = ?, location_latitude = ?,
               location_longitude = ?, location_detail_address = ? WHERE id = ?""",
            "도로명주소", java.math.BigDecimal("37.1234568"), java.math.BigDecimal("127.1234568"), "2층",
            currentSessionId,
        )
        insertTeamSession(jdbcTemplate, currentGenerationId)
    }

    given("과거 Generation을 수료한 OB와 현재 활동 Generation의 토요일 세션") {
        val userId = insertUser(jdbcTemplate, "past-ob", "+821022220001")
        val pastGenerationId = insertGeneration(jdbcTemplate, 2701, "2025-01-01", "2025-06-30")
        insertMembership(jdbcTemplate, userId, pastGenerationId, "OB", "OB")
        insertAuthSession(jdbcTemplate, userId, "ob-access-token", FIXED_NOW.plusSeconds(3600))

        `when`("이번 주 세션을 조회하면") {
            then("현재 Generation 세션은 보이지만 출석 자격 없음으로 반환한다") {
                mockMvc.perform(
                    get("/api/sessions/current-week")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ob-access-token"),
                )
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.weekStartDate").value("2026-10-18"))
                    .andExpect(jsonPath("$.weekEndDate").value("2026-10-24"))
                    .andExpect(jsonPath("$.session.sessionId").value(currentSessionId))
                    .andExpect(jsonPath("$.session.type").value("REGULAR"))
                    .andExpect(jsonPath("$.session.endTime").value("18:00:00"))
                    .andExpect(jsonPath("$.session.roadAddress").value("도로명주소"))
                    .andExpect(jsonPath("$.session.latitude").value(37.1234568))
                    .andExpect(jsonPath("$.session.detailAddress").value("2층"))
                    .andExpect(jsonPath("$.session.attendanceStatus").value("NOT_ELIGIBLE"))
                    .andExpect(jsonPath("$.session.attendanceDisplayStatus").value(null as String?))
            }
        }

        `when`("현재 기수 전체 일정을 조회하면") {
            then("과거 기수 OB도 현재 기수의 REGULAR과 TEAM 세션을 모두 조회한다") {
                mockMvc.perform(
                    get("/api/generations/current/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ob-access-token"),
                )
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.generationNumber").value(3301))
                    .andExpect(jsonPath("$.sessions.length()").value(2))
                    .andExpect(jsonPath("$.sessions[0].type").value("REGULAR"))
                    .andExpect(jsonPath("$.sessions[0].roadAddress").value("도로명주소"))
                    .andExpect(jsonPath("$.sessions[0].longitude").value(127.1234568))
                    .andExpect(jsonPath("$.sessions[0].dayOfWeek").value("SATURDAY"))
                    .andExpect(jsonPath("$.sessions[1].type").value("TEAM"))
                    .andExpect(jsonPath("$.sessions[1].location").value(null as String?))
                    .andExpect(jsonPath("$.sessions[1].roadAddress").value(null as String?))
                    .andExpect(jsonPath("$.sessions[1].latitude").value(null as Number?))
            }
        }
    }

    given("현재 Generation PLAYER와 시작 10분 전 세션") {
        val userId = insertUser(jdbcTemplate, "current-player", "+821022220002")
        jdbcTemplate.update(
            """INSERT INTO members(user_id, review_status, review_source, role, reviewed_at)
               VALUES (?, 'APPROVED', 'AUTOMATIC', 'PLAYER', ?)""",
            userId, Timestamp.from(FIXED_NOW.minusSeconds(3600)),
        )
        insertMembership(jdbcTemplate, userId, currentGenerationId, "PLAYER", "PLAYER")
        insertAuthSession(jdbcTemplate, userId, "player-access-token", FIXED_NOW.plusSeconds(3600))

        then("출석 가능 상태를 반환한다") {
            mockMvc.perform(
                get("/api/sessions/current-week")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer player-access-token"),
            )
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.session.attendanceStatus").value("AVAILABLE"))
                .andExpect(jsonPath("$.session.attendanceDisplayStatus").value("UNDECIDED"))
        }
    }

    given("전날 시작해 오늘도 진행 중인 세션") {
        then("홈에 그 세션과 서로 다른 시작일·종료일을 표시한다") {
            rollback {
                jdbcTemplate.update("UPDATE sessions SET starts_at = ? WHERE id = ?",
                    Timestamp.from(Instant.parse("2026-10-23T14:00:00Z")), currentSessionId)
                mockMvc.perform(get("/api/sessions/current-week")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer player-access-token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.session.sessionId").value(currentSessionId))
                    .andExpect(jsonPath("$.session.date").value("2026-10-23"))
                    .andExpect(jsonPath("$.session.endDate").value("2026-10-24"))
            }
        }
    }

    given("현재 PLAYER의 세션별 체크인 기록") {
        fun membership(): Long = jdbcTemplate.queryForObject(
            "SELECT m.id FROM memberships m JOIN users u ON u.id = m.user_id WHERE u.oidc_subject = 'current-player' AND m.generation_id = ?",
            Long::class.java, currentGenerationId,
        )!!

        then("본인 인증 완료는 CHECKED_IN이고 다른 PLAYER는 AVAILABLE을 유지한다") {
            rollback {
                jdbcTemplate.update(
                    "INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method) VALUES (?, ?, ?, 'PRESENT', ?, 'CODE')",
                    currentGenerationId, currentSessionId, membership(), Timestamp.from(FIXED_NOW.minusSeconds(60)),
                )
                val otherUser = insertUser(jdbcTemplate, "other-current-player", "+821022220004")
                insertMembership(jdbcTemplate, otherUser, currentGenerationId, "PLAYER", "PLAYER")
                insertAuthSession(jdbcTemplate, otherUser, "other-player-access-token", FIXED_NOW.plusSeconds(3600))
                mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer player-access-token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("CHECKED_IN"))
                mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer other-player-access-token"))
                    .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value("AVAILABLE"))
            }
        }

        fun expectDisplayStatus(uiStatus: String, displayStatus: String, vararg historyDetails: String) {
            val auth = "Bearer player-access-token"
            mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.session.sessionId").value(currentSessionId))
                .andExpect(jsonPath("$.session.attendanceStatus").value(uiStatus))
                .andExpect(jsonPath("$.session.attendanceDisplayStatus").value(displayStatus))
                .andExpect(jsonPath("$.session.canSubmitTeamPhoto").value(false))
            val history = mockMvc.perform(get("/api/attendance-history").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.items[0].sessionId").value(currentSessionId))
                .andExpect(jsonPath("$.items[0].attendanceDetails.length()").value(historyDetails.size))
            historyDetails.forEachIndexed { index, detail ->
                history.andExpect(jsonPath("$.items[0].attendanceDetails[$index]").value(detail))
            }
        }

        then("정규 세션의 실제 도착·퇴장 판정과 레거시 공결이 출석 이력과 일치한다") {
            rollback {
                jdbcTemplate.update("UPDATE sessions SET starts_at = ?, ends_at = ? WHERE id = ?",
                    Timestamp.from(FIXED_NOW.minusSeconds(7200)), Timestamp.from(FIXED_NOW), currentSessionId)
                val member = membership()
                jdbcTemplate.update(
                    """INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status,
                       checked_in_at, early_leave_at, verification_method)
                       VALUES (?, ?, ?, 'LATE_ONE_HOUR', ?, ?, 'CODE')""",
                    currentGenerationId, currentSessionId, member,
                    Timestamp.from(FIXED_NOW.minusSeconds(5400)), Timestamp.from(FIXED_NOW.minusSeconds(900)),
                )
                expectDisplayStatus("CHECKED_IN", "LATE_AND_EARLY_LEAVE", "UNEXCUSED_LATE_ONE_HOUR", "UNEXCUSED_EARLY_LEAVE_ONE_HOUR")

                jdbcTemplate.update(
                    """UPDATE attendance_records SET staff_override_status = 'EXCUSED_ABSENCE'
                       WHERE session_id = ? AND membership_id = ?""",
                    currentSessionId, member,
                )
                expectDisplayStatus("NOT_OPEN", "EXCUSED_ABSENCE", "EXCUSED_ABSENCE")
            }
        }

        then("운영진의 현재 출석 정정과 결석 정정을 즉시 반영한다") {
            rollback {
                jdbcTemplate.update("UPDATE sessions SET starts_at = ? WHERE id = ?",
                    Timestamp.from(FIXED_NOW.minusSeconds(600)), currentSessionId)
                val staffId = jdbcTemplate.queryForObject(
                    "INSERT INTO staff(login_id, password_hash) VALUES ('checked-in-staff', crypt('test-only', gen_salt('bf', 12))) RETURNING id", Long::class.java,
                )!!
                jdbcTemplate.update("INSERT INTO staff_sessions(session_id, staff_id, access_token_hash, created_at) VALUES (?, ?, ?, now())",
                    UUID.randomUUID(), staffId, sha256ForTest("checked-in-staff-token"))
                val path = "/api/admin/generations/$currentGenerationId/sessions/$currentSessionId/attendance/${membership()}"
                mockMvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, "Bearer checked-in-staff-token")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["PRESENT"],"reason":"현장 정정"}"""))
                    .andExpect(status().isOk)
                expectDisplayStatus("CHECKED_IN", "PRESENT", "PRESENT")
                mockMvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, "Bearer checked-in-staff-token")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["UNEXCUSED_LATE_ONE_HOUR","UNEXCUSED_EARLY_LEAVE_ONE_HOUR"],"reason":"복합 정정"}"""))
                    .andExpect(status().isOk)
                expectDisplayStatus("CHECKED_IN", "LATE_AND_EARLY_LEAVE", "UNEXCUSED_LATE_ONE_HOUR", "UNEXCUSED_EARLY_LEAVE_ONE_HOUR")
                mockMvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, "Bearer checked-in-staff-token")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["ABSENT"],"reason":"현장 재정정"}"""))
                    .andExpect(status().isOk)
                expectDisplayStatus("NOT_OPEN", "ABSENT", "ABSENT")
            }
        }
    }

    given("TEAM 세션의 최종 제출 사진과 참석자 명단") {
        fun submittedPhoto(): Long {
            jdbcTemplate.update("""UPDATE sessions SET session_type = 'TEAM', starts_at = ?, location_name = NULL, location_url = NULL,
                location_road_address = NULL, location_latitude = NULL, location_longitude = NULL, location_detail_address = NULL WHERE id = ?""",
                Timestamp.from(FIXED_NOW.minusSeconds(3000)), currentSessionId)
            val member = jdbcTemplate.queryForObject("SELECT id FROM memberships WHERE generation_id = ? AND user_id = (SELECT id FROM users WHERE oidc_subject = 'current-player')",
                Long::class.java, currentGenerationId)!!
            val team = jdbcTemplate.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '심사 테스트팀') RETURNING id", Long::class.java, currentGenerationId)!!
            jdbcTemplate.update("UPDATE memberships SET team_id = ? WHERE id = ?", team, member)
            val other = insertUser(jdbcTemplate, "pending-other-player", "+821022220005")
            insertMembership(jdbcTemplate, other, currentGenerationId, "PLAYER", "PLAYER")
            insertAuthSession(jdbcTemplate, other, "pending-other-token", FIXED_NOW.plusSeconds(3600))
            jdbcTemplate.update("UPDATE memberships SET team_id = ? WHERE user_id = ? AND generation_id = ?", team, other, currentGenerationId)
            val key = "test-photo-${UUID.randomUUID()}"
            val upload = jdbcTemplate.queryForObject("""INSERT INTO team_attendance_photo_uploads(generation_id, session_id, team_id,
                uploader_membership_id, image_key, content_type, size_bytes, checksum_sha256, expires_at, submitted_at)
                VALUES (?, ?, ?, ?, ?, 'image/png', 1, ?, ?, ?) RETURNING id""", Long::class.java,
                currentGenerationId, currentSessionId, team, member, key, "a".repeat(64),
                Timestamp.from(FIXED_NOW.plusSeconds(300)), Timestamp.from(FIXED_NOW.minusSeconds(60)))!!
            val photo = jdbcTemplate.queryForObject("""INSERT INTO team_attendance_photos(upload_id, generation_id, session_id, team_id,
                uploader_membership_id, image_key, object_version_id, content_type, size_bytes, checksum_sha256, uploaded_at, submitted_at)
                VALUES (?, ?, ?, ?, ?, ?, 'test-version', 'image/png', 1, ?, ?, ?) RETURNING id""", Long::class.java,
                upload, currentGenerationId, currentSessionId, team, member, key, "a".repeat(64),
                Timestamp.from(FIXED_NOW.minusSeconds(120)), Timestamp.from(FIXED_NOW.minusSeconds(60)))!!
            jdbcTemplate.update("""INSERT INTO team_attendance_photo_members(photo_id, membership_id, user_name, selected)
                SELECT ?, m.id, '테스트 팀원', m.id = ? FROM memberships m WHERE m.generation_id = ? AND m.team_id = ?""",
                photo, member, currentGenerationId, team)
            return photo
        }
        fun staff() {
            val actor = jdbcTemplate.queryForObject("INSERT INTO staff(login_id, password_hash) VALUES ('pending-review-staff', crypt('test-only', gen_salt('bf', 12))) RETURNING id", Long::class.java)!!
            jdbcTemplate.update("INSERT INTO staff_sessions(session_id, staff_id, access_token_hash, created_at) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), actor, sha256ForTest("pending-staff-token"), Timestamp.from(FIXED_NOW))
        }
        fun expectState(
            expected: String,
            token: String = "player-access-token",
            canSubmit: Boolean? = null,
            displayStatus: String? = null,
        ) {
            mockMvc.perform(get("/api/sessions/current-week").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                .andExpect(status().isOk).andExpect(jsonPath("$.session.attendanceStatus").value(expected))
                .also { if (canSubmit != null) it.andExpect(jsonPath("$.session.canSubmitTeamPhoto").value(canSubmit)) }
                .also { if (displayStatus != null) it.andExpect(jsonPath("$.session.attendanceDisplayStatus").value(displayStatus)) }
        }
        fun decide(photo: Long, decision: String) {
            mockMvc.perform(post("/api/admin/generations/$currentGenerationId/sessions/$currentSessionId/team-attendance-photos/$photo/decision")
                .header(HttpHeaders.AUTHORIZATION, "Bearer pending-staff-token").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("""{"decision":"$decision"}"""))
                .andExpect(status().isOk)
        }

        then("시작 정각에 AVAILABLE을 반환하고 조기 마감하면 NOT_OPEN을 반환한다") {
            rollback {
                jdbcTemplate.update("""UPDATE sessions SET session_type = 'TEAM', location_name = NULL, location_url = NULL, location_road_address = NULL, location_latitude = NULL, location_longitude = NULL, location_detail_address = NULL WHERE id = ?""", currentSessionId)
                expectState("NOT_OPEN")
                jdbcTemplate.update("UPDATE sessions SET starts_at = ? WHERE id = ?", Timestamp.from(FIXED_NOW), currentSessionId)
                expectState("AVAILABLE")
                jdbcTemplate.update("UPDATE sessions SET attendance_closed_at = ? WHERE id = ?", Timestamp.from(FIXED_NOW), currentSessionId)
                expectState("NOT_OPEN")
            }
        }

        then("PENDING 사진의 제출 당시 팀원은 모두 확인 중이고 REGULAR은 해당 상태가 나오지 않는다") {
            rollback {
                submittedPhoto()
                mockMvc.perform(get("/api/sessions/current-week")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer player-access-token"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.session.type").value("TEAM"))
                    .andExpect(jsonPath("$.session.endTime").value("18:00:00"))
                expectState("PENDING_APPROVAL")
                expectState("PENDING_APPROVAL", "pending-other-token", canSubmit = true)
                jdbcTemplate.update("UPDATE sessions SET session_type = 'REGULAR', location_name = '테스트 장소' WHERE id = ?", currentSessionId)
                expectState("AVAILABLE")
            }
        }

        then("운영진이 사진을 승인하면 확인 중에서 CHECKED_IN으로 전환한다") {
            rollback {
                val photo = submittedPhoto()
                staff()
                expectState("PENDING_APPROVAL")
                decide(photo, "APPROVED")
                expectState("CHECKED_IN", canSubmit = false, displayStatus = "PRESENT")
                expectState("ABSENT", "pending-other-token", canSubmit = false, displayStatus = "ABSENT")
            }
        }

        then("거절 교체 삭제된 사진은 확인 중으로 표시하지 않는다") {
            rollback {
                val photo = submittedPhoto()
                staff()
                decide(photo, "REJECTED")
                expectState("REJECTED", canSubmit = true)
                expectState("AVAILABLE", "pending-other-token", canSubmit = true)
                jdbcTemplate.update("UPDATE sessions SET ends_at = ? WHERE id = ?", Timestamp.from(FIXED_NOW), currentSessionId)
                expectState("REJECTED", canSubmit = false)
                expectState("NOT_OPEN", "pending-other-token", canSubmit = false)
                jdbcTemplate.update("UPDATE sessions SET ends_at = ? WHERE id = ?", Timestamp.from(FIXED_NOW.plusSeconds(3600)), currentSessionId)
                jdbcTemplate.update("UPDATE team_attendance_photos SET status = 'REPLACED' WHERE id = ?", photo)
                expectState("AVAILABLE")
                jdbcTemplate.update("UPDATE team_attendance_photos SET status = 'PENDING', deleted_at = ? WHERE id = ?", Timestamp.from(FIXED_NOW), photo)
                expectState("AVAILABLE")
            }
        }

        then("개인 수동 결석 정정은 대기 사진과 이후 승인보다 우선한다") {
            rollback {
                val photo = submittedPhoto()
                staff()
                val member = jdbcTemplate.queryForObject("SELECT id FROM memberships WHERE generation_id = ? AND user_id = (SELECT id FROM users WHERE oidc_subject = 'current-player')", Long::class.java, currentGenerationId)!!
                mockMvc.perform(patch("/api/admin/generations/$currentGenerationId/sessions/$currentSessionId/attendance/$member")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer pending-staff-token").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("""{"statuses":["ABSENT"],"reason":"현장 수동 정정"}"""))
                    .andExpect(status().isOk)
                expectState("NOT_OPEN")
                decide(photo, "APPROVED")
                expectState("NOT_OPEN")
            }
        }
    }

    given("만료 시각이 현재 시각과 같은 access token") {
        val userId = insertUser(jdbcTemplate, "expired-user", "+821022220003")
        insertAuthSession(jdbcTemplate, userId, "expired-access-token", FIXED_NOW)

        then("401을 반환한다") {
            mockMvc.perform(
                get("/api/sessions/current-week")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer expired-access-token"),
            )
                .andExpect(status().isUnauthorized)
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
        }
    }
})

private fun insertUser(jdbcTemplate: JdbcTemplate, subject: String, phoneNumber: String): Long =
    jdbcTemplate.queryForObject(
        """
        INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
        VALUES ('사용자', ?, 'KAKAO', ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        phoneNumber,
        subject,
    )!!

private fun insertGeneration(
    jdbcTemplate: JdbcTemplate,
    number: Int,
    startedAt: String,
    endedAt: String,
): Long = jdbcTemplate.queryForObject(
        """
        INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
        VALUES (?, ?, ?::date, ?::date)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        number,
        "${number}기",
        startedAt,
        endedAt,
    )!!

private fun insertMembership(
    jdbcTemplate: JdbcTemplate,
    userId: Long,
    generationId: Long,
    joinedAs: String,
    status: String,
) {
    jdbcTemplate.update(
        """
        INSERT INTO memberships (user_id, generation_id, joined_as, status, joined_at, status_changed_at)
        VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        """.trimIndent(),
        userId,
        generationId,
        joinedAs,
        status,
    )
}

private fun insertSaturdaySession(jdbcTemplate: JdbcTemplate, generationId: Long): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO sessions (
        generation_id, name, session_type, starts_at, ends_at, location_name, location_url
    ) VALUES (?, '유저 플로우 리뷰', 'REGULAR', ?, ?, 'DMC 첨단산업센터', NULL)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    generationId,
    Timestamp.from(Instant.parse("2026-10-24T05:00:00Z")),
    Timestamp.from(Instant.parse("2026-10-24T09:00:00Z")),
)!!

private fun insertTeamSession(jdbcTemplate: JdbcTemplate, generationId: Long) {
    jdbcTemplate.update(
        """
        INSERT INTO sessions (
            generation_id, name, session_type, starts_at, ends_at, location_name, location_url
        ) VALUES (?, '팀 세션', 'TEAM', ?, ?, NULL, NULL)
        """.trimIndent(),
        generationId,
        Timestamp.from(Instant.parse("2026-10-25T04:00:00Z")),
        Timestamp.from(Instant.parse("2026-10-25T09:00:00Z")),
    )
}

private fun insertAuthSession(
    jdbcTemplate: JdbcTemplate,
    userId: Long,
    accessToken: String,
    accessExpiresAt: Instant,
) {
    jdbcTemplate.update(
        """
        INSERT INTO auth_sessions (
            session_id, user_id, access_token_hash, refresh_token_hash, access_expires_at, refresh_expires_at
        ) VALUES (?, ?, ?, ?, ?, ?)
        """.trimIndent(),
        UUID.randomUUID(),
        userId,
        sha256ForTest(accessToken),
        sha256ForTest("refresh-$accessToken"),
        Timestamp.from(accessExpiresAt),
        Timestamp.from(FIXED_NOW.plusSeconds(7200)),
    )
}

@TestConfiguration(proxyBeanMethods = false)
internal class CurrentWeekSessionFixedClockConfiguration {
    @Bean
    @Primary
    fun fixedClock(): Clock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC)

    @Bean
    @Primary
    fun fixedClockAttendanceHistory(port: AttendanceHistoryQueryPort, clock: Clock): AttendanceHistoryService =
        AttendanceHistoryService(port, clock)
}

private val FIXED_NOW: Instant = Instant.parse("2026-10-24T04:50:00Z")

private fun sha256ForTest(value: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
