package backend.yappplus.user.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.attendance.persistence.PostgresAttendanceScoreQueryAdapter
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.member.application.AdminMemberGenerationNotFoundException
import backend.yappplus.member.application.AdminMemberConflictException
import backend.yappplus.member.application.AdminMemberPersistenceException
import backend.yappplus.member.application.AdminMemberFilter
import backend.yappplus.member.application.AdminMemberManagementPort
import backend.yappplus.member.application.CorrectAdminMemberCommand
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest(classes = [AdminMemberManagementTestApplication::class], properties = [
    "spring.config.import=classpath:application-db.yml",
    "spring.autoconfigure.exclude=org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
])
@ApplyExtension(SpringExtension::class)
internal class AdminMemberManagementAdapterIntegrationTest @Autowired constructor(
    private val port: AdminMemberManagementPort,
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
) : BehaviorSpec({
    given("선택 기수의 승인된 OB 회원과 기존 PLAYER 회원") {
        `when`("현재 상태와 Position을 정정하면") {
            then("PLAYER 이력이 없는 OB 점수는 null이고 정정 후 100점과 두 필드 감사 이력이 남는다") {
                val fixture = memberFixture(jdbc)
                val before = port.detail(fixture.generationId, fixture.obMemberId)
                val corrected = port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.obMemberId,
                    Position.SERVER, MembershipStatus.PLAYER, before.revision, fixture.staffId))
                before.item.attendanceScore shouldBe null
                corrected.item.attendanceScore shouldBe 100
                corrected.item.position shouldBe Position.SERVER
                corrected.revision shouldBe before.revision + 1
                corrected.changes.map { it.field }.toSet() shouldBe setOf("STATUS", "POSITION")
                corrected.changes.all { it.changedByStaffId == fixture.staffId } shouldBe true
                jdbc.queryForObject("SELECT joined_as FROM memberships WHERE id = ?", String::class.java,
                    corrected.item.membershipId) shouldBe "OB"
            }

            then("같은 값을 다시 저장하면 revision과 이력이 늘지 않고 오래된 revision은 거부된다") {
                val fixture = memberFixture(jdbc)
                val before = port.detail(fixture.generationId, fixture.obMemberId)
                val corrected = port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.obMemberId,
                    Position.SERVER, MembershipStatus.PLAYER, before.revision, fixture.staffId))
                val same = port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.obMemberId,
                    Position.SERVER, MembershipStatus.PLAYER, corrected.revision, fixture.staffId))
                same.revision shouldBe corrected.revision
                same.changes.size shouldBe corrected.changes.size
                shouldThrow<AdminMemberConflictException> {
                    port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.obMemberId,
                        Position.DESIGN, MembershipStatus.OB, before.revision, fixture.staffId))
                }
            }
        }

        `when`("팀 선택지와 목록 필터를 조회하면") {
            then("팀의 PLAYER 수만 세고 Team 필터는 OB를 제외한다") {
            val fixture = memberFixture(jdbc)
            jdbc.update("UPDATE memberships SET position = 'SERVER' WHERE member_id IN (?, ?)", fixture.obMemberId, fixture.playerMemberId)
            val options = port.teamOptions(fixture.generationId)
            val all = port.list(fixture.generationId, AdminMemberFilter(null, null, null), null, 20)
            val filtered = port.list(fixture.generationId, AdminMemberFilter(null, null, fixture.teamId), null, 20)
            val byPosition = port.list(fixture.generationId, AdminMemberFilter(null, Position.SERVER, null), null, 20)
                options.single { it.teamId == fixture.teamId }.playerMemberCount shouldBe 1
                all.items.map { it.memberId }.toSet() shouldBe setOf(fixture.obMemberId, fixture.playerMemberId)
                filtered.items.map { it.memberId } shouldBe listOf(fixture.playerMemberId)
                byPosition.items.map { it.memberId } shouldBe listOf(fixture.playerMemberId)
            }
        }

        `when`("PLAYER가 OB로 정정되면") {
            then("확정 감점이 없어도 누적 100점과 Team 연결을 유지한다") {
                val fixture = memberFixture(jdbc)
                val before = port.detail(fixture.generationId, fixture.playerMemberId)
                val after = port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.playerMemberId,
                    before.item.position, MembershipStatus.OB, before.revision, fixture.staffId))
                after.item.attendanceScore shouldBe 100
                after.item.teamName shouldBe "첫 팀"
                jdbc.queryForObject("SELECT team_id FROM memberships WHERE id = ?", Long::class.java,
                    after.item.membershipId) shouldBe fixture.teamId
            }
        }

        `when`("마감된 출석 기록이 있는 PLAYER를 OB로 정정하면") {
            then("마감 당시 확정된 감점을 현재 상태와 무관하게 유지한다") {
                val fixture = memberFixture(jdbc)
                val membershipId = port.detail(fixture.generationId, fixture.playerMemberId).item.membershipId
                val sessionId = closedSession(jdbc, fixture.generationId)
                jdbc.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, score_delta)
                    VALUES (?, ?, ?, 'ABSENT', -20)""".trimIndent(), fixture.generationId, sessionId, membershipId)
                val before = port.detail(fixture.generationId, fixture.playerMemberId)
                before.item.attendanceScore shouldBe 80
                val after = port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.playerMemberId,
                    before.item.position, MembershipStatus.OB, before.revision, fixture.staffId))
                after.item.attendanceScore shouldBe 80
            }
        }

        `when`("PLAYER 이력이 없는 OB에게 확정 출석 행이 있으면") {
            then("100점으로 덮지 않고 확정 데이터 불일치를 반환한다") {
                val fixture = memberFixture(jdbc)
                val membershipId = jdbc.queryForObject("SELECT id FROM memberships WHERE member_id = ?", Long::class.java,
                    fixture.obMemberId)!!
                val sessionId = closedSession(jdbc, fixture.generationId)
                jdbc.update("""INSERT INTO attendance_records(generation_id, session_id, membership_id, presence_status, score_delta)
                    VALUES (?, ?, ?, 'ABSENT', -20)""".trimIndent(), fixture.generationId, sessionId, membershipId)
                shouldThrow<AttendanceScoreInconsistentException> { port.detail(fixture.generationId, fixture.obMemberId) }
            }
        }

        `when`("마감 당시 PLAYER의 출석 행이 빠지면") {
            then("기본 점수로 대체하지 않고 무결성 오류를 반환한다") {
                val fixture = memberFixture(jdbc)
                closedSession(jdbc, fixture.generationId)
                shouldThrow<AttendanceScoreInconsistentException> { port.detail(fixture.generationId, fixture.playerMemberId) }
            }
        }

        `when`("감사 이력의 Staff FK가 거부되면") {
            then("상태·revision·기존 상태 이력까지 함께 롤백한다") {
                val fixture = memberFixture(jdbc)
                val before = port.detail(fixture.generationId, fixture.obMemberId)
                shouldThrow<AdminMemberPersistenceException> {
                    port.correct(CorrectAdminMemberCommand(fixture.generationId, fixture.obMemberId,
                        Position.SERVER, MembershipStatus.PLAYER, before.revision, Long.MAX_VALUE))
                }
                val after = port.detail(fixture.generationId, fixture.obMemberId)
                after.item.status shouldBe MembershipStatus.OB
                after.item.position shouldBe null
                after.revision shouldBe before.revision
                after.changes shouldBe emptyList()
                jdbc.queryForObject("SELECT count(*) FROM membership_status_histories WHERE membership_id = ?",
                    Int::class.java, after.item.membershipId) shouldBe 0
            }
        }

        `when`("서로 다른 Staff 정정이 같은 revision으로 동시에 도착하면") {
            then("한 요청만 기록하고 다른 요청은 충돌로 거부한다") {
                val fixture = memberFixture(jdbc)
                val memberId = fixture.obMemberId
                val start = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val attempts = listOf(Position.SERVER to MembershipStatus.PLAYER,
                        Position.DESIGN to MembershipStatus.DEFERRED).map { (position, status) ->
                        executor.submit<String> {
                            check(start.await(10, TimeUnit.SECONDS))
                            try {
                                port.correct(CorrectAdminMemberCommand(fixture.generationId, memberId,
                                    position, status, 0, fixture.staffId))
                                "updated"
                            } catch (_: AdminMemberConflictException) { "conflict" }
                        }
                    }
                    start.countDown()
                    attempts.map { it.get(10, TimeUnit.SECONDS) }.toSet() shouldBe setOf("updated", "conflict")
                    val detail = port.detail(fixture.generationId, memberId)
                    detail.revision shouldBe 1
                    detail.changes.size shouldBe 2
                } finally {
                    start.countDown()
                    executor.shutdownNow()
                }
            }
        }
    }
    given("동일 회원의 새 활동 기수 소속") {
        then("다섯 상태를 원본 변경 없이 부여하고 최초 승인 원본과 명단을 보존한다") {
            val f = memberFixture(jdbc)
            val user = jdbc.queryForObject("SELECT user_id FROM members WHERE id=?", Long::class.java, f.obMemberId)!!
            val before = jdbc.queryForObject("SELECT row_to_json(ms)::text FROM memberships ms WHERE member_id=?", String::class.java, f.obMemberId)
            listOf(MembershipStatus.PLAYER, MembershipStatus.OB, MembershipStatus.COMPLETED_MEMBER,
                MembershipStatus.DEFERRED, MembershipStatus.STAFF).forEach { selected ->
                val target = additionalGeneration(jdbc)
                jdbc.update("INSERT INTO generation_roster_entries(generation_id,name,phone_number,position,roster_role,registered_by_staff_id) SELECT ?,u.name,u.phone_number,'SERVER',?,? FROM users u WHERE u.id=?", target, selected.name, f.staffId, user)
                val result = port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId,
                    Position.SERVER, selected, 0, f.staffId, target))
                result.generationId shouldBe target
                result.item.status shouldBe selected
                result.revision shouldBe 0
                result.item.teamName shouldBe null
                jdbc.queryForObject("SELECT joined_as FROM memberships WHERE id=?", String::class.java, result.item.membershipId) shouldBe if (selected == MembershipStatus.STAFF) "STAFF"
                    else if (selected == MembershipStatus.OB) "OB" else "PLAYER"
                jdbc.queryForObject("SELECT selected_membership_status FROM member_review_histories WHERE member_id=? AND generation_id=?", String::class.java, f.obMemberId, target) shouldBe selected.name
                jdbc.queryForObject("SELECT status FROM generation_roster_entries WHERE generation_id=?", String::class.java, target) shouldBe "AVAILABLE"
            }
            jdbc.queryForObject("SELECT row_to_json(ms)::text FROM memberships ms WHERE member_id=? AND generation_id=?", String::class.java, f.obMemberId, f.generationId) shouldBe before
            jdbc.queryForObject("SELECT role FROM members WHERE id=?", String::class.java, f.obMemberId) shouldBe "OB"
        }
        then("동일 대상 기수의 동시 요청 중 하나만 생성되고 WITHDRAWN도 덮어쓰지 않는다") {
            val f = memberFixture(jdbc)
            val target = additionalGeneration(jdbc)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val jobs = (1..2).map {
                    executor.submit(java.util.concurrent.Callable {
                        start.await()
                        runCatching { port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId,
                            Position.SERVER, MembershipStatus.STAFF, 0, f.staffId, target)) }
                    })
                }
                start.countDown()
                val results = jobs.map { it.get(30, TimeUnit.SECONDS) }
                results.count { it.isSuccess } shouldBe 1
                results.count { it.exceptionOrNull() is AdminMemberConflictException } shouldBe 1
            } finally { executor.shutdownNow() }
            jdbc.update("UPDATE memberships SET status='WITHDRAWN',withdrawn_at=CURRENT_TIMESTAMP WHERE generation_id=? AND member_id=?", target, f.obMemberId)
            shouldThrow<AdminMemberConflictException> { port.correct(CorrectAdminMemberCommand(f.generationId,
                f.obMemberId, Position.SERVER, MembershipStatus.STAFF, 0, f.staffId, target)) }
            shouldThrow<AdminMemberGenerationNotFoundException> { port.correct(CorrectAdminMemberCommand(f.generationId,
                f.obMemberId, Position.SERVER, MembershipStatus.OB, 0, f.staffId, Long.MAX_VALUE)) }
        }
    }
    given("여러 기수에 속한 회원의 전역 이름 정정") {
        then("소속마다 revision을 한 번만 증가시키고 다른 기수의 stale 정정과 중복 대상에서 원자적으로 보호한다") {
            val f = memberFixture(jdbc)
            val target = additionalGeneration(jdbc)
            port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId, Position.SERVER,
                MembershipStatus.STAFF, 0, f.staffId, target))
            val name = "가".repeat(100)
            val changed = port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId, Position.SERVER,
                MembershipStatus.OB, 0, f.staffId, name = name))
            changed.revision shouldBe 1
            val other = port.detail(target, f.obMemberId)
            other.item.name shouldBe name
            other.revision shouldBe 1
            other.changes.count { it.field == "NAME" && it.after == name } shouldBe 1
            shouldThrow<AdminMemberConflictException> { port.correct(CorrectAdminMemberCommand(target, f.obMemberId,
                Position.SERVER, MembershipStatus.STAFF, 0, f.staffId)) }
            shouldThrow<AdminMemberConflictException> { port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId,
                Position.SERVER, MembershipStatus.STAFF, 1, f.staffId, target, "실패할 이름")) }
            port.detail(f.generationId, f.obMemberId).item.name shouldBe name
            port.detail(f.generationId, f.obMemberId).revision shouldBe 1
            port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId, Position.SERVER,
                MembershipStatus.OB, 1, f.staffId, name = name)).revision shouldBe 1
        }
        then("탈퇴 트랜잭션의 이름 감사 비식별화도 함께 롤백된다") {
            val f = memberFixture(jdbc)
            val result = port.correct(CorrectAdminMemberCommand(f.generationId, f.obMemberId, Position.SERVER,
                MembershipStatus.OB, 0, f.staffId, name = "전역 이름"))
            val user = jdbc.queryForObject("SELECT user_id FROM members WHERE id=?", Long::class.java, f.obMemberId)!!
            TransactionTemplate(transactionManager).executeWithoutResult { tx ->
                jdbc.update("UPDATE users SET name=NULL,phone_number=NULL,oidc_subject=NULL,oidc_email=NULL,deleted_at=CURRENT_TIMESTAMP WHERE id=?", user)
                jdbc.queryForObject("SELECT count(*) FROM user_admin_name_changes WHERE user_id=? AND before_name IS NULL AND after_name IS NULL AND anonymized_at IS NOT NULL", Int::class.java, user) shouldBe 1
                tx.setRollbackOnly()
            }
            jdbc.queryForObject("SELECT name FROM users WHERE id=?", String::class.java, user) shouldBe "전역 이름"
            jdbc.queryForObject("SELECT after_name FROM user_admin_name_changes WHERE user_id=?", String::class.java, user) shouldBe "전역 이름"
            port.detail(f.generationId, f.obMemberId).revision shouldBe result.revision
        }
    }

})

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(PostgresAttendanceScoreQueryAdapter::class, PostgresAdminMemberManagementAdapter::class)
internal class AdminMemberManagementTestApplication {
    @Bean @ServiceConnection fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}

private data class AdminMemberFixture(val generationId: Long, val staffId: Long, val teamId: Long,
    val obMemberId: Long, val playerMemberId: Long)
private val fixtureSequence = AtomicInteger(5000)
private fun memberFixture(jdbc: JdbcTemplate): AdminMemberFixture {
    val suffix = fixtureSequence.incrementAndGet()
    val activityStart = LocalDate.of(2026, 1, 1).plusDays((suffix - 5000L) * 4)
    val generationId = jdbc.queryForObject("""INSERT INTO generations(number, name, activity_started_at, activity_ended_at)
        VALUES (?, '관리 기수', ?, ?) RETURNING id""".trimIndent(), Long::class.java, suffix, activityStart, activityStart.plusDays(3))!!
    val staffId = jdbc.queryForObject("""INSERT INTO staff(login_id, password_hash)
        VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id""".trimIndent(), Long::class.java, "admin-member-$suffix")!!
    val teamId = jdbc.queryForObject("INSERT INTO teams(generation_id, name) VALUES (?, '첫 팀') RETURNING id",
        Long::class.java, generationId)!!
    fun insert(status: String, joinedAs: String, name: String): Long {
        val userId = jdbc.queryForObject("""INSERT INTO users(name, phone_number, oidc_provider, oidc_subject, created_at)
            VALUES (?, ?, 'APPLE', ?, ?) RETURNING id""".trimIndent(), Long::class.java,
            name, "+8210$suffix${if (status == "OB") "0001" else "0002"}", "$name-$suffix",
            java.sql.Timestamp.from(Instant.parse("2026-10-01T00:00:00Z")))!!
        val memberId = jdbc.queryForObject("""INSERT INTO members(user_id, review_status, review_source, role, reviewed_by_staff_id, reviewed_at)
            VALUES (?, 'APPROVED', 'STAFF', ?, ?, CURRENT_TIMESTAMP) RETURNING id""".trimIndent(), Long::class.java,
            userId, joinedAs, staffId)!!
        jdbc.update("""INSERT INTO memberships(user_id, member_id, generation_id, joined_as, status,
            joined_at, status_changed_at, team_id) VALUES (?, ?, ?, ?, ?, TIMESTAMPTZ '2026-01-01 00:00:00+09',
            TIMESTAMPTZ '2026-01-01 00:00:00+09', ?)""".trimIndent(), userId, memberId, generationId,
            joinedAs, status, teamId)
        return memberId
    }
    return AdminMemberFixture(generationId, staffId, teamId,
        insert("OB", "OB", "OB회원"), insert("PLAYER", "PLAYER", "PLAYER회원"))
}

private fun closedSession(jdbc: JdbcTemplate, generationId: Long): Long {
    val date = jdbc.queryForObject("SELECT activity_started_at FROM generations WHERE id = ?", LocalDate::class.java,
        generationId)!!
    val startsAt = date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().plusSeconds(3600)
    return jdbc.queryForObject("""INSERT INTO sessions(generation_id, name, session_type, starts_at, ends_at,
        location_name, location_url, attendance_closed_at) VALUES (?, '관리 점수 세션', 'REGULAR', ?, ?, '테스트',
        'https://example.com', ?) RETURNING id""".trimIndent(), Long::class.java, generationId,
        java.sql.Timestamp.from(startsAt), java.sql.Timestamp.from(startsAt.plusSeconds(3600)),
        java.sql.Timestamp.from(startsAt.plusSeconds(7200)))!!
}

private fun additionalGeneration(jdbc: JdbcTemplate): Long {
    val suffix = fixtureSequence.incrementAndGet()
    val date = LocalDate.of(2100, 1, 1).plusDays((suffix - 5000L) * 4)
    return jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES(?,'추가 기수',?,?) RETURNING id",
        Long::class.java, suffix, date, date.plusDays(3))!!
}
