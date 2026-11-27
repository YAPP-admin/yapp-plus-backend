package backend.yappplus.user.application

import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class UserProfileServiceTest : BehaviorSpec({
    val today = Instant.parse("2026-11-08T15:30:00Z")
    val clock = Clock.fixed(today, ZoneOffset.UTC)
    fun membership(number: Int, from: String, to: String, status: MembershipStatus = MembershipStatus.PLAYER,
                   position: Position? = Position.SERVER) = UserProfileMembership(
        number.toLong(), number, LocalDate.parse(from), LocalDate.parse(to), status, position)
    fun service(vararg memberships: UserProfileMembership, allWithdrawn: Boolean = false) = UserProfileService(
        UserProfileQueryPort { UserProfileRecord(7, "홍길동", memberships.toList(), allWithdrawn) }, clock)

    given("여러 기수 소속을 가진 사용자") {
        `when`("현재 활동 기수보다 높은 번호의 미래 기수가 있으면") {
            then("현재 활동 기수의 회원 상태와 직군을 반환한다") {
                val current = membership(26, "2026-11-01", "2027-04-30", MembershipStatus.OB, Position.DESIGN)
                val future = membership(27, "2027-05-01", "2027-10-31")
                service(current, future).find(UserId(7)) shouldBe
                    UserProfileView(7, "홍길동", MembershipStatus.OB, 26, 26, Position.DESIGN)
            }
        }
        `when`("현재 활동 소속이 없고 미래 기수만 있으면") {
            then("가장 높은 번호의 미래 기수를 반환한다") {
                service(membership(26, "2027-01-01", "2027-04-30"),
                    membership(27, "2027-05-01", "2027-10-31", position = null))
                    .find(UserId(7)).generationNumber shouldBe 27
            }
        }
        `when`("현재 활동 소속이 없고 지난 기수가 여러 개면") {
            then("가장 높은 번호의 기수를 반환한다") {
                service(membership(24, "2025-11-01", "2026-04-30"),
                    membership(25, "2026-05-01", "2026-10-31"))
                    .find(UserId(7)).generationNumber shouldBe 25
            }
        }
        `when`("활동 시작일과 종료일을 조회하면") {
            then("두 경계일을 활동 기간에 포함하고 Asia/Seoul 날짜를 사용한다") {
                val start = membership(26, "2026-11-09", "2026-11-09")
                val later = membership(27, "2027-01-01", "2027-02-01")
                service(start, later).find(UserId(7)).generationNumber shouldBe 26
            }
        }
        `when`("현재 활동 소속이 둘이면") {
            then("임의로 고르지 않고 충돌 오류를 낸다") {
                shouldThrow<UserProfileGenerationConflictException> {
                    service(membership(26, "2026-11-01", "2027-04-30"),
                        membership(27, "2026-11-09", "2027-05-01")).find(UserId(7))
                }
            }
        }
    }
    given("유효한 소속이 없는 사용자") {
        `when`("소속 자체가 없으면") {
            then("사용자 정보와 네 개의 null을 반환한다") {
                service().find(UserId(7)) shouldBe UserProfileView(7, "홍길동", null, null, null, null)
            }
        }
        `when`("기수 소속이 WITHDRAWN만 있으면") {
            then("탈퇴 사용자 접근을 거부한다") {
                shouldThrow<UserProfileNotFoundException> {
                    service(membership(25, "2026-05-01", "2026-10-31", MembershipStatus.WITHDRAWN),
                        allWithdrawn = true).find(UserId(7))
                }
            }
        }
        `when`("현재 기수는 WITHDRAWN이고 지난 기수는 유효하면") {
            then("WITHDRAWN을 제외하고 지난 기수를 선택한다") {
                val view = service(membership(25, "2026-05-01", "2026-10-31", MembershipStatus.OB),
                    membership(26, "2026-11-01", "2027-04-30", MembershipStatus.WITHDRAWN)).find(UserId(7))
                view.generationNumber shouldBe 25
            }
        }
        `when`("조회 시점에 사용자가 삭제됐으면") {
            then("무소속과 구분해 인증 실패로 처리한다") {
                shouldThrow<UserProfileNotFoundException> {
                    UserProfileService(UserProfileQueryPort { null }, clock).find(UserId(7))
                }
            }
        }
    }
})
