package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.time.Instant

class AttendanceRecordTest : BehaviorSpec({
    val checkedInAt = Instant.parse("2026-10-17T05:05:00Z")

    given("미정 상태의 출석 기록") {
        `when`("코드로 출석하면") {
            then("출석 시각과 인증 방법이 기록된다") {
                val attendance = anAttendanceRecord()

                attendance.checkIn(checkedInAt, AttendanceVerificationMethod.CODE)

                attendance.presenceStatus shouldBe AttendancePresenceStatus.PRESENT
                attendance.checkedInAt shouldBe checkedInAt
                attendance.verificationMethod shouldBe AttendanceVerificationMethod.CODE
            }
        }
    }

    given("출석한 회원") {
        `when`("지각 후 조퇴하면") {
            then("두 출결 사실을 함께 기록한다") {
                val attendance = anAttendanceRecord()
                attendance.checkIn(checkedInAt, AttendanceVerificationMethod.CODE)

                attendance.recordLate(checkedInAt)
                attendance.recordEarlyLeave(checkedInAt.plusSeconds(3_600))

                attendance.incidents.map { it.type } shouldContainExactlyInAnyOrder setOf(
                    AttendanceIncidentType.LATE,
                    AttendanceIncidentType.EARLY_LEAVE,
                )
            }
        }

        `when`("동일한 지각을 중복 기록하면") {
            then("중복 지각 기록을 거부한다") {
                val attendance = anAttendanceRecord()
                attendance.checkIn(checkedInAt, AttendanceVerificationMethod.CODE)
                attendance.recordLate(checkedInAt)

                shouldThrow<IllegalArgumentException> {
                    attendance.recordLate(checkedInAt.plusSeconds(60))
                }
            }
        }
    }

    given("결석한 회원") {
        `when`("지각을 기록하면") {
            then("결석과 지각은 공존할 수 없으므로 실패한다") {
                val attendance = anAttendanceRecord()
                attendance.markAbsent()

                shouldThrow<IllegalArgumentException> {
                    attendance.recordLate(checkedInAt)
                }
            }
        }
    }

    given("미정 상태의 공결 대상 회원") {
        `when`("STAFF가 사유와 함께 공결을 승인하면") {
            then("공결을 독립 상태와 감사 정보로 기록한다") {
                val attendance = anAttendanceRecord()
                val excusedAt = checkedInAt.plusSeconds(60)

                attendance.markExcusedAbsence("병원 진료", StaffId(7), excusedAt)

                attendance.presenceStatus shouldBe AttendancePresenceStatus.EXCUSED_ABSENCE
                attendance.excusedAbsenceReason shouldBe "병원 진료"
                attendance.excusedByStaffId shouldBe StaffId(7)
                attendance.excusedAt shouldBe excusedAt
                attendance.checkedInAt shouldBe null
                attendance.verificationMethod shouldBe null
                attendance.incidents shouldBe emptySet()
            }
        }

        `when`("공백 사유로 공결을 승인하면") {
            then("승인을 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    anAttendanceRecord().markExcusedAbsence(" ", StaffId(7), checkedInAt)
                }
            }
        }
    }

    given("운영진이 구간을 명시한 조퇴 기록을 복원할 때") {
        listOf(AttendancePresenceStatus.EARLY_LEAVE_ONE_HOUR, AttendancePresenceStatus.EARLY_LEAVE_THREE_HOUR).forEach { status ->
            then("$status 상태는 출석 시각과 인증 방법을 가진 채 유지한다") {
                val record = AttendanceRecord(generationId = GenerationId(29), sessionId = SessionId(1), membershipId = MembershipId(1),
                    presenceStatus = status, checkedInAt = checkedInAt, verificationMethod = AttendanceVerificationMethod.STAFF)
                record.presenceStatus shouldBe status
                record.checkedInAt shouldBe checkedInAt
                record.verificationMethod shouldBe AttendanceVerificationMethod.STAFF
            }
            then("$status 상태도 출석 시각이나 인증 방법 누락을 거절한다") {
                shouldThrow<IllegalArgumentException> {
                    AttendanceRecord(generationId = GenerationId(29), sessionId = SessionId(1), membershipId = MembershipId(1), presenceStatus = status)
                }
                shouldThrow<IllegalArgumentException> {
                    AttendanceRecord(generationId = GenerationId(29), sessionId = SessionId(1), membershipId = MembershipId(1), presenceStatus = status, checkedInAt = checkedInAt)
                }
            }
        }
    }

})

private fun anAttendanceRecord() = AttendanceRecord(
    generationId = GenerationId(29),
    sessionId = SessionId(1),
    membershipId = MembershipId(1),
)
