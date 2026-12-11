package backend.yappplus.session.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionLocation
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.session.application.DeleteSessionResult
import backend.yappplus.session.application.SessionManagementPort
import backend.yappplus.session.application.SessionDateConflictException
import backend.yappplus.session.application.UpdateSessionResult
import backend.yappplus.attendance.AttendanceReportType
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.TeamPhotoPort
import backend.yappplus.attendance.application.TeamPhotoSubmitCommand
import backend.yappplus.attendance.application.TeamPhotoInspect
import backend.yappplus.attendance.application.TeamPhotoUnavailableException
import backend.yappplus.session.application.SessionTransactionRunner
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.assertions.throwables.shouldThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.sql.Timestamp
import java.math.BigDecimal
import org.springframework.dao.DataIntegrityViolationException

@SpringBootTest(
    classes = [SessionManagementAdapterIntegrationTestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
@ApplyExtension(SpringExtension::class)
class SessionManagementAdapterIntegrationTest @Autowired constructor(
    private val port: SessionManagementPort,
    private val transactionRunner: SessionTransactionRunner,
    private val jdbcTemplate: JdbcTemplate,
    private val reports: AttendanceReportCommandPort,
    private val photos: TeamPhotoPort,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    given("마감 시각이 저장된 정규·팀 세션") {
        then("저장된 마이크로초 시각과 NULL을 목록 projection에서 그대로 복원한다") {
            TransactionTemplate(transactionManager).executeWithoutResult { tx ->
                try {
                    val generation=jdbcTemplate.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (6152,'마감 projection','2800-01-01','2800-12-31') RETURNING id",Long::class.java)!!
                    val closedAt=Instant.parse("2026-11-25T01:02:03.123456Z")
                    SessionType.entries.forEachIndexed { index,type ->
                        val at=Instant.parse("2800-01-01T05:00:00Z").plusSeconds(index*604800L)
                        val session=port.insert(GenerationSession(null,GenerationId(generation),"마감 projection",type,at,at.plusSeconds(14400),if(type==SessionType.REGULAR)SessionLocation("장소")else null))
                        port.findActive(GenerationId(generation)).single{it.session.id==session}.session.attendanceClosedAt shouldBe null
                        jdbcTemplate.update("UPDATE sessions SET attendance_closed_at=? WHERE id=?",java.sql.Timestamp.from(closedAt),session.value)
                        port.findActive(GenerationId(generation)).single{it.session.id==session}.session.attendanceClosedAt shouldBe closedAt
                        jdbcTemplate.update("UPDATE sessions SET attendance_closed_at=NULL WHERE id=?",session.value)
                        port.findActive(GenerationId(generation)).single{it.session.id==session}.session.attendanceClosedAt shouldBe null
                    }
                } finally { tx.setRollbackOnly() }
            }
        }
    }

    given("도로명주소와 좌표가 있는 REGULAR 세션") {
        val generationId = insertGeneration(jdbcTemplate, 250)
        val original = GenerationSession(
            generationId = GenerationId(generationId), name = "장소 정보 세션", type = SessionType.REGULAR,
            startsAt = Instant.parse("2026-11-14T05:00:00Z"), endsAt = Instant.parse("2026-11-14T09:00:00Z"),
            location = SessionLocation("장소명", "https://example.com/location", "도로명주소",
                BigDecimal("37.1234568"), BigDecimal("127.1234568"), "2층"),
        )
        val sessionId = transactionRunner.required { port.insert(original) }

        then("네 속성과 기존 URL을 정밀도 손실 없이 저장하고 복원한다") {
            val found = port.findActive(GenerationId(generationId)).single().session.location!!
            found.name shouldBe "장소명"
            found.url shouldBe "https://example.com/location"
            found.roadAddress shouldBe "도로명주소"
            found.latitude shouldBe BigDecimal("37.1234568")
            found.longitude shouldBe BigDecimal("127.1234568")
            found.detailAddress shouldBe "2층"
        }

        then("출석 마감 뒤 장소명은 그대로 두고 좌표와 상세주소만 바꾸어도 수정한다") {
            jdbcTemplate.update("UPDATE sessions SET attendance_closed_at = now() WHERE id = ?", sessionId.value)
            val changed = original.copy(id = sessionId, location = original.location!!.copy(
                latitude = BigDecimal("37.7654321"), detailAddress = "3층"))
            transactionRunner.required { port.update(changed) } shouldBe UpdateSessionResult.UPDATED
            val found = port.findActive(GenerationId(generationId)).single().session.location!!
            found.latitude shouldBe BigDecimal("37.7654321")
            found.detailAddress shouldBe "3층"
            found.url shouldBe "https://example.com/location"
        }

        then("장소명은 그대로 두고 도로명주소만 바꾸어도 저장하고 URL을 유지한다") {
            val stored = port.findActive(GenerationId(generationId)).single().session
            val changed = stored.copy(location = stored.location!!.copy(roadAddress = "새 도로명주소"))
            transactionRunner.required { port.update(changed) } shouldBe UpdateSessionResult.UPDATED
            val found = port.findActive(GenerationId(generationId)).single().session.location!!
            found.roadAddress shouldBe "새 도로명주소"
            found.url shouldBe "https://example.com/location"
        }

        then("DB는 TEAM 장소와 불완전한 REGULAR 주소 묶음을 거절한다") {
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("UPDATE sessions SET session_type = 'TEAM' WHERE id = ?", sessionId.value)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("UPDATE sessions SET location_longitude = NULL WHERE id = ?", sessionId.value)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("UPDATE sessions SET location_latitude = 91 WHERE id = ?", sessionId.value)
            }
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("UPDATE sessions SET location_detail_address = ' ' WHERE id = ?", sessionId.value)
            }
        }
    }

    given("새 주소 값이 없는 기존 REGULAR 세션") {
        val generationId = insertGeneration(jdbcTemplate, 251)
        val sessionId = jdbcTemplate.queryForObject(
            """INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at, location_name, location_url)
               VALUES (?, '기존 세션', 'REGULAR', ?, ?, '기존 장소', 'https://example.com/old') RETURNING id""",
            Long::class.java, generationId, Timestamp.from(Instant.parse("2026-11-21T05:00:00Z")),
            Timestamp.from(Instant.parse("2026-11-21T09:00:00Z")),
        )!!
        then("기존 장소명과 URL을 보존하고 신규 네 값은 null로 복원한다") {
            val location = port.findActive(GenerationId(generationId)).single().session.location!!
            location.name shouldBe "기존 장소"
            location.url shouldBe "https://example.com/old"
            location.roadAddress shouldBe null
            location.latitude shouldBe null
            location.longitude shouldBe null
            location.detailAddress shouldBe null
        }
        then("레거시 행에 상세주소만 채우는 DB 쓰기는 거절한다") {
            shouldThrow<DataIntegrityViolationException> {
                jdbcTemplate.update("UPDATE sessions SET location_detail_address = '2층' WHERE id = ?", sessionId)
            }
        }
    }

    given("기수에 등록된 세션") {
        val generationId = insertGeneration(jdbcTemplate, 201)
        val sessionId = transactionRunner.required {
            port.insert(
                GenerationSession(
                    generationId = GenerationId(generationId),
                    name = "text 장소 세션",
                    type = SessionType.REGULAR,
                    startsAt = Instant.parse("2026-10-17T05:00:00Z"),
                    endsAt = Instant.parse("2026-10-17T09:00:00Z"),
                    location = SessionLocation("강남 모임 공간"),
                ),
            )
        }

        `when`("활성 세션을 조회하면") {
            val sessions = port.findActive(GenerationId(generationId))

            then("URL 없이 저장된 장소와 빈 출결 요약을 반환한다") {
                sessions.single().session.location?.url shouldBe null
                sessions.single().attendanceCodeIssued shouldBe false
                sessions.single().totalCount shouldBe 0
            }
        }

        `when`("같은 KST 날짜의 활성 세션 존재 여부를 확인하면") {
            then("등록된 날짜만 true를 반환한다") {
                port.activeSessionExistsOn(GenerationId(generationId), LocalDate.of(2026, 10, 17)) shouldBe true
                port.activeSessionExistsOn(GenerationId(generationId), LocalDate.of(2026, 10, 18)) shouldBe false
            }
        }

        `when`("사전 확인 뒤 동시에 같은 토요일 세션을 저장하면") {
            then("DB unique violation을 세션 날짜 충돌로 변환한다") {
                shouldThrow<SessionDateConflictException> {
                    transactionRunner.required {
                        port.insert(
                            GenerationSession(
                                generationId = GenerationId(generationId),
                                name = "동시 중복 세션",
                                type = SessionType.REGULAR,
                                startsAt = Instant.parse("2026-10-17T06:00:00Z"),
                                endsAt = Instant.parse("2026-10-17T10:00:00Z"),
                                location = SessionLocation("다른 장소"),
                            ),
                        )
                    }
                }
            }
        }

        `when`("세션을 soft delete하면") {
            val result = transactionRunner.required { port.delete(GenerationId(generationId), sessionId) }

            then("삭제 결과를 반환하고 활성 목록에서 제외한다") {
                result shouldBe DeleteSessionResult.DELETED
                port.findActive(GenerationId(generationId)) shouldBe emptyList()
                jdbcTemplate.queryForObject(
                    "SELECT deleted_at IS NOT NULL FROM sessions WHERE id = ?",
                    Boolean::class.java,
                    sessionId.value,
                ) shouldBe true
            }
        }
    }

    given("세션이 없는 기수에 같은 토요일 세션을 동시에 등록하는 경우") {
        val generationId = insertGeneration(jdbcTemplate, 202)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        then("한 건만 성공하고 다른 요청은 날짜 충돌로 실패한다") {
            val results = listOf(1, 2).map { number ->
                executor.submit<Result<SessionId>> {
                    runCatching {
                        transactionRunner.required {
                            ready.countDown()
                            check(start.await(5, TimeUnit.SECONDS))
                            port.insert(
                                GenerationSession(
                                    generationId = GenerationId(generationId),
                                    name = "동시 세션 $number",
                                    type = SessionType.REGULAR,
                                    startsAt = Instant.parse("2026-10-24T0${4 + number}:00:00Z"),
                                    endsAt = Instant.parse("2026-10-24T0${7 + number}:00:00Z"),
                                    location = SessionLocation("장소 $number"),
                                ),
                            )
                        }
                    }
                }
            }
            check(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val completed = results.map { it.get(10, TimeUnit.SECONDS) }
            completed.count(Result<SessionId>::isSuccess) shouldBe 1
            completed.count { it.exceptionOrNull() is SessionDateConflictException } shouldBe 1
            executor.shutdownNow()
        }
    }

    given("출석 코드만 발급된 REGULAR 세션") {
        val generationId = insertGeneration(jdbcTemplate, 203)
        val original = GenerationSession(
            generationId = GenerationId(generationId), name = "기존 세션", type = SessionType.REGULAR,
            startsAt = Instant.parse("2026-10-17T05:00:00Z"), endsAt = Instant.parse("2026-10-17T09:00:00Z"),
            location = SessionLocation("기존 장소"),
        )
        val sessionId = transactionRunner.required { port.insert(original) }
        val staffId = jdbcTemplate.queryForObject(
            "INSERT INTO staff(login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
            Long::class.java, "session-update-${UUID.randomUUID()}",
        )!!
        jdbcTemplate.update(
            """INSERT INTO session_attendance_code_states(session_id, generation_id, current_code, revision, first_issued_at, last_issued_at, last_issued_by_staff_id)
               VALUES (?, ?, 1234, 1, now(), now(), ?)""",
            sessionId.value, generationId, staffId,
        )
        val changed = original.copy(id = sessionId, name = "변경 세션", startsAt = original.startsAt.plusSeconds(600), endsAt = original.endsAt.plusSeconds(600))

        then("코드 발급만 있는 상태에서 시간과 이름을 바꾸되 유형 변경은 거부한다") {
            transactionRunner.required { port.update(changed) } shouldBe UpdateSessionResult.UPDATED
            transactionRunner.required { port.update(changed.copy(type = SessionType.TEAM, location = null)) } shouldBe UpdateSessionResult.CONFLICT
            port.findActive(GenerationId(generationId)).single().session.startsAt shouldBe changed.startsAt
        }

        then("실제 인증이 생긴 뒤에는 시간 변경을 막고 동일 시간의 이름 변경은 허용한다") {
            transactionRunner.required { port.update(changed) } shouldBe UpdateSessionResult.UPDATED
            val userId = insertTestUser(jdbcTemplate)
            val membershipId = insertTestMembership(jdbcTemplate, userId, generationId)
            jdbcTemplate.update(
                """INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method)
                   VALUES (?, ?, ?, 'PRESENT', ?, 'CODE')""",
                generationId, sessionId.value, membershipId, Timestamp.from(changed.startsAt),
            )
            transactionRunner.required { port.update(changed.copy(endsAt = changed.endsAt.plusSeconds(60))) } shouldBe UpdateSessionResult.CONFLICT
            transactionRunner.required { port.update(changed.copy(name = "표시만 변경")) } shouldBe UpdateSessionResult.UPDATED
        }
    }

    given("TEAM 사진 업로드 예약만 존재하는 세션") {
        val generationId = insertGeneration(jdbcTemplate, 204)
        val teamId = jdbcTemplate.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '수정 테스트 팀') RETURNING id", Long::class.java, generationId)!!
        val userId = insertTestUser(jdbcTemplate)
        val membershipId = insertTestMembership(jdbcTemplate, userId, generationId, teamId)
        val original = GenerationSession(
            generationId = GenerationId(generationId), name = "팀 세션", type = SessionType.TEAM,
            startsAt = Instant.parse("2026-10-24T05:00:00Z"), endsAt = Instant.parse("2026-10-24T09:00:00Z"), location = null,
        )
        val sessionId = transactionRunner.required { port.insert(original) }
        val imageKey = "attendance/team/${UUID.randomUUID()}"
        jdbcTemplate.update(
            """INSERT INTO team_attendance_photo_uploads(generation_id, session_id, team_id, uploader_membership_id,
                   image_key, content_type, size_bytes, checksum_sha256, expires_at)
                   VALUES (?, ?, ?, ?, ?, 'image/png', 100, 'checksum', now() + interval '10 minutes')""",
            generationId, sessionId.value, teamId, membershipId, imageKey,
        )

        then("사진 최종 제출 전에는 시각과 유형 변경을 허용한다") {
            val changed = original.copy(id = sessionId, type = SessionType.REGULAR, location = SessionLocation("변경 장소"),
                startsAt = original.startsAt.plusSeconds(600), endsAt = original.endsAt.plusSeconds(600))
            transactionRunner.required { port.update(changed) } shouldBe UpdateSessionResult.UPDATED
            port.findActive(GenerationId(generationId)).single().session.type shouldBe SessionType.REGULAR
            shouldThrow<TeamPhotoUnavailableException> {
                transactionRunner.required {
                    photos.submit(
                        TeamPhotoSubmitCommand(sessionId.value, UserId(userId), imageKey, setOf(membershipId)),
                        TeamPhotoInspect("image/png", 100, "checksum", "version-1", Instant.now()),
                    )
                }
            }
        }
    }

    given("같은 기수에 토요일 세션 두 건이 서로 다른 날짜에 있는 경우") {
        val generationId = insertGeneration(jdbcTemplate, 205)
        val first = GenerationSession(generationId = GenerationId(generationId), name = "첫 세션", type = SessionType.REGULAR,
            startsAt = Instant.parse("2026-10-17T05:00:00Z"), endsAt = Instant.parse("2026-10-17T09:00:00Z"), location = SessionLocation("장소"))
        val second = first.copy(name = "둘째 세션", startsAt = first.startsAt.plusSeconds(604800), endsAt = first.endsAt.plusSeconds(604800))
        transactionRunner.required { port.insert(first) }
        val secondId = transactionRunner.required { port.insert(second) }

        then("둘째 세션을 첫 토요일로 옮기면 DB 중복을 409 대상 오류로 변환한다") {
            shouldThrow<SessionDateConflictException> {
                transactionRunner.required { port.update(second.copy(id = secondId, startsAt = first.startsAt, endsAt = first.endsAt)) }
            }
        }
    }

    given("사전 보고와 출석 마감이 연결된 세션") {
        val generationId = insertGeneration(jdbcTemplate, 206)
        val original = GenerationSession(generationId = GenerationId(generationId), name = "보고 대상", type = SessionType.REGULAR,
            startsAt = Instant.parse("2026-10-31T05:00:00Z"), endsAt = Instant.parse("2026-10-31T09:00:00Z"), location = SessionLocation("장소"))
        val sessionId = transactionRunner.required { port.insert(original) }
        val userId = insertTestUser(jdbcTemplate)
        val membershipId = insertTestMembership(jdbcTemplate, userId, generationId)
        jdbcTemplate.update(
            """INSERT INTO attendance_report_submissions(generation_id, session_id, membership_id, report_type, submitted_at)
               VALUES (?, ?, ?, 'LATE', now())""",
            generationId, sessionId.value, membershipId,
        )
        val stored = original.copy(id = sessionId)

        then("현행 보고만 존재해도 세션 삭제를 거절하고 보고와 세션을 보존한다") {
            transactionRunner.required { port.delete(GenerationId(generationId), sessionId) } shouldBe DeleteSessionResult.CONFLICT
            jdbcTemplate.queryForObject("SELECT deleted_at FROM sessions WHERE id=?", Timestamp::class.java, sessionId.value) shouldBe null
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE session_id=?", Long::class.java, sessionId.value) shouldBe 1L
        }

        then("보고 이후에는 시간 변경을 막고 같은 값과 이름 변경은 허용한다") {
            transactionRunner.required { port.update(stored.copy(startsAt = stored.startsAt.plusSeconds(60))) } shouldBe UpdateSessionResult.CONFLICT
            transactionRunner.required { port.update(stored) } shouldBe UpdateSessionResult.UPDATED
            transactionRunner.required { port.update(stored.copy(name = "이름만 변경")) } shouldBe UpdateSessionResult.UPDATED
        }

        then("마감 뒤에도 이름과 장소는 바꾸지만 시간은 바꾸지 못한다") {
            jdbcTemplate.update("UPDATE sessions SET attendance_closed_at = now() WHERE id = ?", sessionId.value)
            transactionRunner.required { port.update(stored.copy(name = "마감 후 변경", location = SessionLocation("새 장소"))) } shouldBe UpdateSessionResult.UPDATED
            transactionRunner.required { port.update(stored.copy(endsAt = stored.endsAt.plusSeconds(60))) } shouldBe UpdateSessionResult.CONFLICT
        }
    }

    given("보고 제출이 세션 수정 잠금 뒤에 대기하는 경우") {
        val saturday = LocalDate.now(ZoneId.of("Asia/Seoul")).with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
        val generationId = jdbcTemplate.queryForObject(
            "INSERT INTO generations(number, name, activity_started_at, activity_ended_at) VALUES (207, '동시보고테스트', ?, ?) RETURNING id",
            Long::class.java, saturday.minusDays(7), saturday.plusDays(7),
        )!!
        val startsAt = saturday.atTime(14, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant()
        val sessionId = transactionRunner.required {
            port.insert(GenerationSession(generationId = GenerationId(generationId), name = "경합 세션", type = SessionType.REGULAR,
                startsAt = startsAt, endsAt = startsAt.plusSeconds(14400), location = SessionLocation("장소")))
        }
        val userId = insertTestUser(jdbcTemplate)
        insertTestMembership(jdbcTemplate, userId, generationId)

        fun primeActivitySnapshot() {
            check(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pg_stat_activity", Long::class.java)!! > 0)
        }

        listOf("통계 snapshot 선조회" to true, "worker 연결 선준비" to false).forEach { (order, snapshotFirst) ->
            then("$order 순서에서도 10회 모두 변경된 일정의 보고를 저장하지 않는다") {
                repeat(10) { iteration ->
                    val description = "$order ${iteration + 1}회"
                    val executor = Executors.newSingleThreadExecutor()
                    val workerMayProceed = CountDownLatch(1)
                    var pending: Future<Result<Unit>>? = null
                    try {
                        val result = transactionRunner.required {
                            jdbcTemplate.queryForObject("SELECT id FROM sessions WHERE id = ? FOR UPDATE", Long::class.java, sessionId.value)
                            val holderPid = jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!
                            if (snapshotFirst) primeActivitySnapshot()
                            val workerReady = CompletableFuture<Int>()
                            val worker = executor.submit<Result<Unit>> {
                                runCatching {
                                    transactionRunner.required {
                                        workerReady.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Int::class.java)!!)
                                        check(workerMayProceed.await(15, TimeUnit.SECONDS)) { "보고 worker 진행 신호 대기 시간 초과" }
                                        reports.submit(UserId(userId), backend.yappplus.attendance.AttendanceReportSelection.of(listOf(AttendanceReportType.LATE), "테스트 사유"))
                                        Unit
                                    }
                                }.onFailure { workerReady.completeExceptionally(it) }
                            }
                            pending = worker
                            val workerPid = try {
                                workerReady.get(15, TimeUnit.SECONDS)
                            } catch (failure: Exception) {
                                val type = (failure.cause ?: failure).javaClass.simpleName
                                error("$description: 보고 연결 준비 실패 ($type)")
                            }
                            check(workerPid != holderPid) { "$description: 보고가 별도 연결을 사용하지 않았습니다." }
                            if (!snapshotFirst) primeActivitySnapshot()
                            workerMayProceed.countDown()

                            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                            while (true) {
                                if (worker.isDone) {
                                    val type = worker.get().exceptionOrNull()?.javaClass?.simpleName ?: "completed"
                                    error("$description: 보고가 잠금 대기 전에 종료됐습니다 ($type)")
                                }
                                // Consult the lock manager, not the transaction-cached activity snapshot.
                                val blockedByHolder = jdbcTemplate.queryForObject(
                                    "SELECT ? = ANY(pg_blocking_pids(?))", Boolean::class.java, holderPid, workerPid,
                                ) == true
                                if (blockedByHolder) break
                                check(System.nanoTime() < deadline) { "$description: 세션 수정자의 잠금 대기 확인 시간 초과" }
                                Thread.sleep(20)
                            }
                            jdbcTemplate.update("UPDATE sessions SET ends_at = ends_at + interval '10 minutes' WHERE id = ?", sessionId.value)
                            worker
                        }
                        val failure = result.get(15, TimeUnit.SECONDS).exceptionOrNull()
                        check(failure is AttendanceReportSessionChangedException) {
                            "$description: 변경된 일정 보고가 올바르게 거절되지 않았습니다 (${failure?.javaClass?.simpleName ?: "completed"})"
                        }
                        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attendance_report_submissions WHERE session_id = ?", Long::class.java, sessionId.value) shouldBe 0L
                    } finally {
                        workerMayProceed.countDown()
                        pending?.cancel(true)
                        executor.shutdownNow()
                        check(executor.awaitTermination(15, TimeUnit.SECONDS)) { "$description: 보고 worker가 종료되지 않았습니다." }
                        // A failed assertion must not leave this scenario's report fixture behind.
                        jdbcTemplate.update("DELETE FROM attendance_report_submissions WHERE session_id = ?", sessionId.value)
                    }
                }
            }
        }
    }

    given("지각과 보고 인원을 함께 조회하는 세션 요약") {
        val start = Instant.parse("2008-10-18T05:00:00Z")
        fun isolated(action: (SummaryStorageFixture) -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { tx ->
            try {
                val generation = insertGeneration(jdbcTemplate, 208)
                val otherGeneration = insertGeneration(jdbcTemplate, 209)
                fun session(gen: Long, type: SessionType, at: Instant): SessionId = port.insert(GenerationSession(
                    generationId = GenerationId(gen), name = "집계 테스트", type = type, startsAt = at,
                    endsAt = at.plusSeconds(14400), location = if (type == SessionType.TEAM) null else SessionLocation("집계 장소")))
                val team = session(generation, SessionType.TEAM, start)
                val regular = session(generation, SessionType.REGULAR, start.plusSeconds(604800))
                val otherSession = session(otherGeneration, SessionType.REGULAR, Instant.parse("2009-10-17T05:00:00Z"))
                val members = (1..6).map { insertTestMembership(jdbcTemplate, insertTestUser(jdbcTemplate), generation) }
                val otherMember = insertTestMembership(jdbcTemplate, insertTestUser(jdbcTemplate), otherGeneration)
                action(SummaryStorageFixture(generation, team, regular, members, otherGeneration, otherSession, otherMember))
            } finally { tx.setRollbackOnly() }
        }
        fun report(generation: Long, session: SessionId, member: Long, type: String) {
            jdbcTemplate.update("INSERT INTO attendance_report_submissions(generation_id,session_id,membership_id,report_type,submitted_at) VALUES (?,?,?,?,?)",
                generation, session.value, member, type, Timestamp.from(start.minusSeconds(3600)))
        }

        then("여러 종류와 반복 보고를 인원으로 중복 제거하고 출결 집계는 증폭하지 않는다") {
            isolated { f ->
                listOf("PRESENT", "LATE_ONE_HOUR", "LATE_THREE_HOUR", "ABSENT", "UNDECIDED", "UNDECIDED").forEachIndexed { index, state ->
                    val checked = if (index < 3) Timestamp.from(start.plusSeconds(listOf(30L, 1800L, 7200L)[index])) else null
                    jdbcTemplate.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status,checked_in_at,verification_method) VALUES (?,?,?,?,?,?)",
                        f.generation, f.team.value, f.members[index], state, checked, if (checked == null) null else "STAFF")
                }
                repeat(3) { report(f.generation, f.team, f.members[0], "LATE") }
                report(f.generation, f.team, f.members[0], "EARLY_LEAVE")
                report(f.generation, f.team, f.members[1], "ABSENT")
                report(f.generation, f.regular, f.members[2], "ABSENT")
                report(f.otherGeneration, f.otherSession, f.otherMember, "LATE")
                // Even a mismatched legacy row must not enter this generation's report count.
                report(f.otherGeneration, f.team, f.otherMember, "LATE")
                val rows = port.findActive(GenerationId(f.generation))
                val summary = rows.single { it.session.id == f.team }
                summary.attendanceCodeIssued shouldBe false
                summary.hasProcessedAttendance shouldBe true
                summary.totalCount shouldBe 6
                summary.presentCount shouldBe 1
                summary.lateCount shouldBe 2
                summary.absentCount shouldBe 1
                summary.undecidedCount shouldBe 2
                summary.reportCount shouldBe 2
                rows.single { it.session.id == f.regular }.reportCount shouldBe 1
                port.findActive(GenerationId(f.otherGeneration)).single().reportCount shouldBe 1
                jdbcTemplate.update("UPDATE sessions SET deleted_at = now() WHERE id = ?", f.regular.value)
                port.findActive(GenerationId(f.generation)).size shouldBe 1
            }
        }

        then("출결이 없거나 미정뿐이면 처리 flag는 false이고 보고 수와 실제 미정 수는 반환한다") {
            isolated { f ->
                var row = port.findActive(GenerationId(f.generation)).single { it.session.id == f.team }
                row.hasProcessedAttendance shouldBe false
                row.totalCount shouldBe 0
                row.lateCount shouldBe 0
                row.reportCount shouldBe 0
                report(f.generation, f.team, f.members[0], "ABSENT")
                f.members.forEach { member -> jdbcTemplate.update("INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status) VALUES (?,?,?,'UNDECIDED')", f.generation, f.team.value, member) }
                row = port.findActive(GenerationId(f.generation)).single { it.session.id == f.team }
                row.hasProcessedAttendance shouldBe false
                row.undecidedCount shouldBe 6
                row.reportCount shouldBe 1
            }
        }
    }

})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(
    JdbcSessionManagementAdapter::class,
    SpringSessionTransactionRunner::class,
    backend.yappplus.attendance.persistence.PostgresAttendanceReportCommandAdapter::class,
    backend.yappplus.attendance.persistence.PostgresAttendanceReportBundleWriter::class,
    JdbcCurrentWeekSessionQueryAdapter::class,
    backend.yappplus.attendance.persistence.PostgresAttendanceReportTimeSource::class,
    backend.yappplus.attendance.persistence.PostgresTeamAttendancePhotoAdapter::class,
    backend.yappplus.attendance.persistence.PostgresAttendanceEventAdapter::class,
)
internal class SessionManagementAdapterIntegrationTestApplication {
    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private fun insertGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
    LocalDate.of(1800 + number, 1, 1),
    LocalDate.of(1800 + number, 12, 31),
)!!

private fun insertTestUser(jdbcTemplate: JdbcTemplate): Long = jdbcTemplate.queryForObject(
    "INSERT INTO users(name, phone_number, oidc_provider, oidc_subject) VALUES ('수정 대상', ?, 'APPLE', ?) RETURNING id",
    Long::class.java,
    "+8210${UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '0').take(8)}",
    UUID.randomUUID().toString(),
)!!

private fun insertTestMembership(jdbcTemplate: JdbcTemplate, userId: Long, generationId: Long, teamId: Long? = null): Long =
    jdbcTemplate.queryForObject(
        """INSERT INTO memberships(user_id, generation_id, joined_as, status, team_id, joined_at, status_changed_at)
           VALUES (?, ?, 'PLAYER', 'PLAYER', ?, now(), now()) RETURNING id""",
        Long::class.java, userId, generationId, teamId,
    )!!

private data class SummaryStorageFixture(
    val generation: Long,
    val team: SessionId,
    val regular: SessionId,
    val members: List<Long>,
    val otherGeneration: Long,
    val otherSession: SessionId,
    val otherMember: Long,
)
