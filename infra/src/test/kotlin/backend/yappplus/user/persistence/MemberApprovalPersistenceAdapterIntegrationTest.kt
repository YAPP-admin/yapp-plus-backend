package backend.yappplus.user.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.member.application.ApproveMemberCommand
import backend.yappplus.member.application.InvalidMemberApprovalException
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberApprovalPort
import backend.yappplus.member.application.MemberApprovalType
import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.user.InvalidMemberRejectionReasonException
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import backend.yappplus.user.GenerationRosterRole
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.Clock
import java.time.LocalDate

@SpringBootTest(
    classes = [MemberApprovalPersistenceAdapterIntegrationTest.TestApplication::class],
    properties = ["spring.config.import=classpath:application-db.yml"],
)
@Transactional
@ApplyExtension(SpringExtension::class)
internal class MemberApprovalPersistenceAdapterIntegrationTest @Autowired constructor(
    private val memberApprovalPort: MemberApprovalPort,
    private val jdbcTemplate: JdbcTemplate,
    private val entityManager: EntityManager,
) : BehaviorSpec({
    val approvedAt = Instant.parse("2026-10-18T00:00:00Z")


    given("STAFF 승인 역할과 다른 최종 상태가 섞인 요청") {
        then("저장 전에 역할 불일치를 거절하고 가입 대기를 유지한다") {
            val actor = insertApprovalStaff(jdbcTemplate, "staff-status-mismatch")
            val user = insertApprovalUser(jdbcTemplate, "+821099441001", "staff-mismatch")
            val member = insertApprovalPendingMember(jdbcTemplate, user)
            val generation = insertApprovalGeneration(jdbcTemplate, 151)
            shouldThrow<InvalidMemberApprovalException> {
                memberApprovalPort.approve(ApproveMemberCommand(MemberId(member), MemberApprovalType.MANUAL,
                    MemberRole.STAFF, Position.SERVER, null, generation, null, MembershipStatus.PLAYER), actor, Instant.now())
            }
            jdbcTemplate.queryForObject("SELECT review_status FROM members WHERE id=?", String::class.java, member) shouldBe "PENDING"
        }
    }
    given("SERVER Position이 등록된 기수 명단과 가입 대기 Member") {
        `when`("명단 승인으로 Membership을 생성하면") {
            val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "position-reviewer")
            val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000002", "roster-position-applicant")
            val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)
            val generationId = insertApprovalGeneration(jdbcTemplate, 145)
            val rosterEntryId = jdbcTemplate.queryForObject(
                """
                INSERT INTO generation_roster_entries (
                    generation_id, name, phone_number, position, status, registered_by_staff_id
                ) VALUES (?, '테스트 회원', '+821010000002', 'SERVER', 'AVAILABLE', ?)
                RETURNING id
                """.trimIndent(),
                Long::class.java,
                generationId,
                reviewerStaffId,
            )!!

            val detail = memberApprovalPort.approve(
                command = ApproveMemberCommand(
                    memberId = MemberId(memberId),
                    approvalType = MemberApprovalType.ROSTER,
                    role = MemberRole.PLAYER,
                    position = null,
                    phoneNumber = null,
                    generationId = null,
                    rosterEntryId = rosterEntryId,
                ),
                reviewerStaffId = reviewerStaffId,
                now = approvedAt,
            )

            then("Position 현재값은 Membership에 저장되고 승인 이력에도 snapshot으로 남는다") {
                detail.memberships.size shouldBe 1
                detail.memberships.single().generationId shouldBe generationId
                detail.memberships.single().joinedAs shouldBe MembershipEntryRole.PLAYER
                detail.memberships.single().status shouldBe MembershipStatus.PLAYER
                detail.memberships.single().position shouldBe Position.SERVER
                jdbcTemplate.queryForObject(
                    "SELECT position FROM memberships WHERE member_id = ?",
                    String::class.java,
                    memberId,
                ) shouldBe "SERVER"
                jdbcTemplate.queryForObject(
                    "SELECT position FROM member_review_histories WHERE member_id = ? AND event_type = 'APPROVED_WITH_ROSTER'",
                    String::class.java,
                    memberId,
                ) shouldBe "SERVER"
            }
        }
    }

    given("명단 역할과 다른 최종 기수 상태를 선택한 가입 대기 Member") {
        `when`("Staff가 DEFERRED로 명단 승인하면") {
            val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "deferred-reviewer")
            val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000018", "deferred-applicant")
            val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)
            val generationId = insertApprovalGeneration(jdbcTemplate, 150)
            val rosterEntryId = requireNotNull(jdbcTemplate.queryForObject(
                """INSERT INTO generation_roster_entries
                   (generation_id, name, phone_number, position, roster_role, status, registered_by_staff_id)
                   VALUES (?, '테스트 회원', '+821010000018', 'SERVER', 'COMPLETED_MEMBER', 'AVAILABLE', ?)
                   RETURNING id""".trimIndent(),
                Long::class.java, generationId, reviewerStaffId,
            ))

            val detail = memberApprovalPort.approve(
                ApproveMemberCommand(
                    memberId = MemberId(memberId),
                    approvalType = MemberApprovalType.ROSTER,
                    role = MemberRole.PLAYER,
                    position = null,
                    phoneNumber = null,
                    generationId = null,
                    rosterEntryId = rosterEntryId,
                    selectedMembershipStatus = MembershipStatus.DEFERRED,
                ),
                reviewerStaffId,
                approvedAt,
            )

            then("PLAYER 진입 경로와 DEFERRED 최종 상태 및 두 역할 snapshot을 남긴다") {
                detail.role shouldBe MemberRole.PLAYER
                detail.memberships.single().joinedAs shouldBe MembershipEntryRole.PLAYER
                detail.memberships.single().status shouldBe MembershipStatus.DEFERRED
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM membership_status_histories h JOIN memberships m ON m.id = h.membership_id WHERE m.member_id = ? AND h.previous_status = 'PLAYER' AND h.changed_status = 'DEFERRED'",
                    Int::class.java, memberId,
                ) shouldBe 1
                jdbcTemplate.queryForObject(
                    "SELECT roster_role_snapshot FROM member_review_histories WHERE member_id = ? AND event_type = 'APPROVED_WITH_ROSTER'",
                    String::class.java, memberId,
                ) shouldBe GenerationRosterRole.COMPLETED_MEMBER.name
                jdbcTemplate.queryForObject(
                    "SELECT selected_membership_status FROM member_review_histories WHERE member_id = ? AND event_type = 'APPROVED_WITH_ROSTER'",
                    String::class.java, memberId,
                ) shouldBe MembershipStatus.DEFERRED.name
            }
        }
    }

    given("수동 승인으로 활동 완료 상태를 선택한 가입 대기 Member") {
        `when`("Staff가 COMPLETED_MEMBER로 승인하면") {
            val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "completed-reviewer")
            val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000019", "completed-applicant")
            val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)
            val generationId = insertApprovalGeneration(jdbcTemplate, 151)

            val detail = memberApprovalPort.approve(
                ApproveMemberCommand(
                    memberId = MemberId(memberId),
                    approvalType = MemberApprovalType.MANUAL,
                    role = MemberRole.PLAYER,
                    position = Position.SERVER,
                    phoneNumber = null,
                    generationId = generationId,
                    rosterEntryId = null,
                    selectedMembershipStatus = MembershipStatus.COMPLETED_MEMBER,
                ),
                reviewerStaffId,
                approvedAt,
            )

            then("PLAYER 진입 경로와 완료 상태 전이 이력을 함께 남긴다") {
                detail.memberships.single().joinedAs shouldBe MembershipEntryRole.PLAYER
                detail.memberships.single().status shouldBe MembershipStatus.COMPLETED_MEMBER
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM membership_status_histories h JOIN memberships m ON m.id = h.membership_id WHERE m.member_id = ? AND h.previous_status = 'PLAYER' AND h.changed_status = 'COMPLETED_MEMBER'",
                    Int::class.java, memberId,
                ) shouldBe 1
                jdbcTemplate.queryForObject(
                    "SELECT selected_membership_status FROM member_review_histories WHERE member_id = ? AND event_type = 'APPROVED_MANUALLY'",
                    String::class.java, memberId,
                ) shouldBe MembershipStatus.COMPLETED_MEMBER.name
            }
        }
    }

    given("수동 승인 대상 Member") {
        `when`("AI_NATIVE Position으로 승인하면") {
            val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "manual-position-reviewer")
            val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000004", "manual-position-applicant")
            val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)
            val generationId = insertApprovalGeneration(jdbcTemplate, 146)

            val detail = memberApprovalPort.approve(
                command = ApproveMemberCommand(
                    memberId = MemberId(memberId),
                    approvalType = MemberApprovalType.MANUAL,
                    role = MemberRole.PLAYER,
                    position = Position.AI_NATIVE,
                    phoneNumber = null,
                    generationId = generationId,
                    rosterEntryId = null,
                ),
                reviewerStaffId = reviewerStaffId,
                now = approvedAt,
            )

            then("수동 입력 Position도 해당 기수 Membership에 저장된다") {
                detail.memberships.single().position shouldBe Position.AI_NATIVE
                jdbcTemplate.queryForObject(
                    "SELECT position FROM memberships WHERE member_id = ?",
                    String::class.java,
                    memberId,
                ) shouldBe "AI_NATIVE"
            }
        }
    }

    given("기수 없는 OB 수동 승인 대상 Member") {
        `when`("Membership 없이 Position만 승인하려 하면") {
            val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "generationless-position-reviewer")
            val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000006", "generationless-position-applicant")
            val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)

            then("Position의 소유 Membership이 없으므로 승인을 거부한다") {
                shouldThrow<InvalidMemberApprovalException> {
                    memberApprovalPort.approve(
                        command = ApproveMemberCommand(
                            memberId = MemberId(memberId),
                            approvalType = MemberApprovalType.MANUAL,
                            role = MemberRole.OB,
                            position = Position.SERVER,
                            phoneNumber = null,
                            generationId = null,
                            rosterEntryId = null,
                        ),
                        reviewerStaffId = reviewerStaffId,
                        now = approvedAt,
                    )
                }
            }
        }
    }

    given("계정이 삭제된 심사 대기 Member") {
        val reviewerStaffId = insertApprovalStaff(jdbcTemplate, "withdrawn-reviewer")
        val applicantUserId = insertApprovalUser(jdbcTemplate, "+821010000078", "withdrawn-applicant")
        val memberId = insertApprovalPendingMember(jdbcTemplate, applicantUserId)
        jdbcTemplate.update(
            "UPDATE users SET name = NULL, phone_number = NULL, oidc_subject = NULL, deleted_at = ? WHERE id = ?",
            java.sql.Timestamp.from(approvedAt), applicantUserId,
        )

        then("대기 목록에서 제외하되 비식별화된 심사 상세는 남긴다") {
            memberApprovalPort.findPending(100, null, null).items.none { it.memberId == memberId } shouldBe true
            val detail = memberApprovalPort.findDetail(MemberId(memberId))!!
            detail.accountDeleted shouldBe true
            detail.name shouldBe null
            detail.phoneNumber shouldBe null
        }
        then("수동 승인과 거절은 모두 거부한다") {
            shouldThrow<MemberConflictException> {
                memberApprovalPort.approve(
                    ApproveMemberCommand(MemberId(memberId), MemberApprovalType.MANUAL, MemberRole.OB, null, null, null, null),
                    reviewerStaffId, approvedAt,
                )
            }
            shouldThrow<MemberConflictException> {
                memberApprovalPort.reject(RejectMemberCommand(MemberId(memberId), "탈퇴 뒤 거절"), reviewerStaffId, approvedAt)
            }
        }
    }

    given("가입 시각과 ID 순서가 다른 대기·거절 회원") {
        val staffId = insertApprovalStaff(jdbcTemplate, "list-reviewer")
        val first = insertApprovalPendingMember(jdbcTemplate, insertApprovalUser(jdbcTemplate, "+821010000091", "list-first"))
        val second = insertApprovalPendingMember(jdbcTemplate, insertApprovalUser(jdbcTemplate, "+821010000092", "list-second"))
        val third = insertApprovalPendingMember(jdbcTemplate, insertApprovalUser(jdbcTemplate, "+821010000093", "list-third"))
        val approved = insertApprovalPendingMember(jdbcTemplate, insertApprovalUser(jdbcTemplate, "+821010000094", "list-approved"))
        val deleted = insertApprovalPendingMember(jdbcTemplate, insertApprovalUser(jdbcTemplate, "+821010000095", "list-deleted"))
        val base = Instant.parse("2026-10-01T00:00:00.123456Z")
        jdbcTemplate.update("UPDATE members SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(base.plusSeconds(2)), first)
        jdbcTemplate.update("UPDATE members SET created_at = ?, review_status = 'REJECTED', review_source = 'STAFF', reviewed_at = ?, reviewed_by_staff_id = ?, rejection_reason = '검토 거절' WHERE id = ?", java.sql.Timestamp.from(base), java.sql.Timestamp.from(base), staffId, second)
        jdbcTemplate.update("UPDATE members SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(base), third)
        jdbcTemplate.update("UPDATE members SET created_at = ?, review_status = 'APPROVED', review_source = 'STAFF', role = 'OB', reviewed_at = ?, reviewed_by_staff_id = ? WHERE id = ?", java.sql.Timestamp.from(base), java.sql.Timestamp.from(base), staffId, approved)
        jdbcTemplate.update("UPDATE members SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(base), deleted)
        jdbcTemplate.update("UPDATE users SET name = NULL, phone_number = NULL, oidc_subject = NULL, deleted_at = ? WHERE id = (SELECT user_id FROM members WHERE id = ?)", java.sql.Timestamp.from(base), deleted)
        val service = MemberApprovalService(memberApprovalPort, Clock.systemUTC())

        then("합산 목록과 상태별 목록은 현재 자격을 기준으로 정렬하고 탈퇴자를 제외한다") {
            val page1 = service.findPending(1, null)
            page1.items.map { it.memberId } shouldBe listOf(second)
            page1.items.single().reviewStatus shouldBe MemberReviewStatus.REJECTED
            val page2 = service.findPending(1, page1.nextCursor)
            page2.items.map { it.memberId } shouldBe listOf(third)
            val page3 = service.findPending(1, page2.nextCursor)
            page3.items.map { it.memberId } shouldBe listOf(first)
            service.findPending(100, null, "PENDING").items.map { it.memberId }.filter { it in setOf(first, second, third, approved, deleted) } shouldBe listOf(third, first)
            service.findPending(100, null, "REJECTED").items.map { it.memberId }.filter { it in setOf(first, second, third, approved, deleted) } shouldBe listOf(second)
            service.findPending(100, second.toString()).items.map { it.memberId }.take(2) shouldBe listOf(third, first)
            service.findPending(100, approved.toString()).items.first().memberId shouldBe first
            service.findPending(100, deleted.toString()).items.first().memberId shouldBe first
        }
        then("신규 커서는 anchor가 삭제되어도 다음 페이지를 조회한다") {
            val cursor = service.findPending(1, null).nextCursor
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", second)
            entityManager.clear()
            service.findPending(100, cursor).items.map { it.memberId }.take(2) shouldBe listOf(third, first)
            shouldThrow<InvalidMemberApprovalException> { service.findPending(100, second.toString()) }
            jdbcTemplate.update(
                "UPDATE members SET review_status = 'REJECTED', review_source = 'STAFF', reviewed_at = ?, reviewed_by_staff_id = ?, rejection_reason = '검토 거절' WHERE id = ?",
                java.sql.Timestamp.from(base), staffId, third,
            )
            entityManager.clear()
            shouldThrow<InvalidMemberApprovalException> { service.findPending(100, cursor, "PENDING") }
            service.findPending(100, cursor).items.map { it.memberId }.take(2) shouldBe listOf(third, first)
            service.findPending(100, null, "PENDING").items.map { it.memberId }.filter { it in setOf(first, third) } shouldBe listOf(first)
            jdbcTemplate.update(
                "UPDATE members SET review_status = 'APPROVED', review_source = 'STAFF', role = 'OB', reviewed_at = ?, reviewed_by_staff_id = ? WHERE id = ?",
                java.sql.Timestamp.from(base), staffId, first,
            )
            entityManager.clear()
            service.findPending(100, cursor).items.map { it.memberId }.filter { it in setOf(first, third) } shouldBe listOf(third)
        }
    }
    given("반려 사유를 직접 저장하는 경계") {
        then("정규화한 사유를 Member와 감사 이력 상세 조회에 동일하게 보존한다") {
            val staffId = insertApprovalStaff(jdbcTemplate, "reason-normalization-reviewer")
            val userId = insertApprovalUser(jdbcTemplate, "+821055559971", "reason-normalization-user")
            val memberId = insertApprovalPendingMember(jdbcTemplate, userId)
            val normalized = "첫째\n둘째\t😀"
            memberApprovalPort.reject(RejectMemberCommand(MemberId(memberId), "  첫째\r\n둘째\t😀  "), staffId, approvedAt)
                .rejectionReason shouldBe normalized
            entityManager.flush()
            entityManager.clear()
            jdbcTemplate.queryForObject("SELECT rejection_reason FROM members WHERE id = ?", String::class.java, memberId) shouldBe normalized
            jdbcTemplate.queryForObject("SELECT rejection_reason FROM member_review_histories WHERE member_id = ? AND event_type = 'REJECTED'", String::class.java, memberId) shouldBe normalized
            memberApprovalPort.findDetail(MemberId(memberId))!!.rejectionReason shouldBe normalized
        }
        then("PostgreSQL의 2000문자 경계에 이모지 2000개를 그대로 저장한다") {
            val staffId = insertApprovalStaff(jdbcTemplate, "reason-unicode-reviewer")
            val userId = insertApprovalUser(jdbcTemplate, "+821055559972", "reason-unicode-user")
            val memberId = insertApprovalPendingMember(jdbcTemplate, userId)
            val reason = "😀".repeat(2000)
            memberApprovalPort.reject(RejectMemberCommand(MemberId(memberId), " $reason "), staffId, approvedAt)
            entityManager.flush()
            entityManager.clear()
            jdbcTemplate.queryForObject("SELECT CHAR_LENGTH(rejection_reason) FROM members WHERE id = ?", Int::class.java, memberId) shouldBe 2000
            jdbcTemplate.queryForObject("SELECT rejection_reason FROM member_review_histories WHERE member_id = ?", String::class.java, memberId) shouldBe reason
        }
        then("제어문자 또는 길이 초과로 거절되면 회원 상태와 감사 기록을 변경하지 않는다") {
            val staffId = insertApprovalStaff(jdbcTemplate, "reason-invalid-reviewer")
            val userId = insertApprovalUser(jdbcTemplate, "+821055559973", "reason-invalid-user")
            val memberId = insertApprovalPendingMember(jdbcTemplate, userId)
            listOf("사유\u0000", "😀".repeat(2001)).forEach { reason ->
                shouldThrow<InvalidMemberRejectionReasonException> {
                    memberApprovalPort.reject(RejectMemberCommand(MemberId(memberId), reason), staffId, approvedAt)
                }
            }
            jdbcTemplate.queryForObject("SELECT review_status FROM members WHERE id = ?", String::class.java, memberId) shouldBe "PENDING"
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM member_review_histories WHERE member_id = ?", Long::class.java, memberId) shouldBe 0L
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = [UserJpaEntity::class])
    @EnableJpaRepositories(basePackageClasses = [MemberJpaRepository::class])
    @Import(MemberApprovalPersistenceAdapter::class)
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private fun insertApprovalUser(jdbcTemplate: JdbcTemplate, phoneNumber: String, subject: String): Long =
    jdbcTemplate.queryForObject(
        """
        INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
        VALUES ('테스트 회원', ?, 'APPLE', ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        phoneNumber,
        subject,
    )!!

private fun insertApprovalStaff(jdbcTemplate: JdbcTemplate, loginId: String): Long =
    jdbcTemplate.queryForObject(
        "INSERT INTO staff (login_id, password_hash) VALUES (?, '$STAFF_TEST_PASSWORD_HASH') RETURNING id",
        Long::class.java,
        loginId,
    )!!

private fun insertApprovalPendingMember(jdbcTemplate: JdbcTemplate, userId: Long): Long =
    jdbcTemplate.queryForObject(
        "INSERT INTO members (user_id) VALUES (?) RETURNING id",
        Long::class.java,
        userId,
    )!!

private fun insertApprovalGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long =
    jdbcTemplate.queryForObject(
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
