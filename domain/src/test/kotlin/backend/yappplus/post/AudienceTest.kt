package backend.yappplus.post

import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec

class AudienceTest : FunSpec({
    test("역할 또는 사용자 대상이 하나 이상 있어야 한다") {
        shouldThrow<IllegalArgumentException> {
            AudienceSet(ownerGenerationId = GenerationId(29))
        }
    }

    test("현재 기수 플레이어와 STAFF, 전체 OB 및 특정 사용자를 함께 대상으로 지정할 수 있다") {
        AudienceSet(
            ownerGenerationId = GenerationId(29),
            roleTargets = setOf(
                AudienceRoleTarget(AudienceTargetScope.GENERATION, AudienceMembershipRole.PLAYER),
                AudienceRoleTarget(AudienceTargetScope.GLOBAL, AudienceMembershipRole.OB),
            ),
            staffTargets = setOf(AudienceStaffTarget(AudienceTargetScope.GENERATION)),
            userTargets = setOf(AudienceUserTarget(UserId(1))),
        )
    }
})
