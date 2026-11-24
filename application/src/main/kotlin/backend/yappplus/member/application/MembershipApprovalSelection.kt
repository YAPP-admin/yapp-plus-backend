package backend.yappplus.member.application

import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus

/** Staff's final status selection, independent of the original roster classification. */
enum class MembershipApprovalSelection(
    val memberRole: MemberRole,
    val joinedAs: MembershipEntryRole,
    val finalStatus: MembershipStatus,
) {
    PLAYER(MemberRole.PLAYER, MembershipEntryRole.PLAYER, MembershipStatus.PLAYER),
    OB(MemberRole.OB, MembershipEntryRole.OB, MembershipStatus.OB),
    STAFF(MemberRole.STAFF, MembershipEntryRole.STAFF, MembershipStatus.STAFF),
    COMPLETED_MEMBER(MemberRole.PLAYER, MembershipEntryRole.PLAYER, MembershipStatus.COMPLETED_MEMBER),
    DEFERRED(MemberRole.PLAYER, MembershipEntryRole.PLAYER, MembershipStatus.DEFERRED),
}
