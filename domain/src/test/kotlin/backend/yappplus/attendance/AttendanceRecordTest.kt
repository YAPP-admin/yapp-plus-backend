package backend.yappplus.attendance

import backend.yappplus.session.SessionId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.MembershipId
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
})

private fun anAttendanceRecord() = AttendanceRecord(
    generationId = GenerationId(29),
    sessionId = SessionId(1),
    membershipId = MembershipId(1),
)
