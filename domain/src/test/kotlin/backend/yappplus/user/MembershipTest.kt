package backend.yappplus.user

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MembershipTest {
    private val joinedAt = Instant.parse("2026-10-01T00:00:00Z")

    @Test
    fun `OB만 운영진이 될 수 있다`() {
        val membership = playerMembership()

        assertFailsWith<IllegalArgumentException> {
            membership.grantAdmin()
        }
    }

    @Test
    fun `OB 운영진이 탈퇴하면 운영 권한이 회수된다`() {
        val membership = playerMembership()
        membership.changeStatus(MembershipStatus.OB, joinedAt.plusSeconds(60))
        membership.grantAdmin()

        membership.changeStatus(MembershipStatus.WITHDRAWN, joinedAt.plusSeconds(120))

        assertEquals(MembershipStatus.WITHDRAWN, membership.status)
        assertFalse(membership.isAdmin)
        assertEquals(joinedAt.plusSeconds(120), membership.withdrawnAt)
    }

    @Test
    fun `OB 자격으로 참여한 멤버십은 PLAYER 상태가 될 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            Membership(
                userId = UserId(1),
                cohortId = CohortId(29),
                joinedAs = MembershipEntryRole.OB,
                status = MembershipStatus.PLAYER,
                joinedAt = joinedAt,
            )
        }
    }

    @Test
    fun `Player는 수료 후 OB가 되어 운영진 권한을 받을 수 있다`() {
        val membership = playerMembership()

        val change = membership.changeStatus(MembershipStatus.OB, joinedAt.plusSeconds(60))
        membership.grantAdmin()

        assertEquals(MembershipStatus.PLAYER, change.previousStatus)
        assertEquals(MembershipStatus.OB, change.changedStatus)
        assertTrue(membership.isAdmin)
    }

    @Test
    fun `탈퇴한 멤버십은 다른 상태로 변경할 수 없다`() {
        val membership = playerMembership()
        membership.changeStatus(MembershipStatus.WITHDRAWN, joinedAt.plusSeconds(60))

        assertFailsWith<IllegalArgumentException> {
            membership.changeStatus(MembershipStatus.PLAYER, joinedAt.plusSeconds(120))
        }
    }

    private fun playerMembership() = Membership(
        userId = UserId(1),
        cohortId = CohortId(28),
        joinedAs = MembershipEntryRole.PLAYER,
        status = MembershipStatus.PLAYER,
        joinedAt = joinedAt,
    )
}
