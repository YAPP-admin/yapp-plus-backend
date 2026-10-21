package backend.yappplus.team.application

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TeamManagementServiceTest : FunSpec({
    test("팀 생성은 최소 한 명의 팀원을 요구한다") {
        val service = TeamManagementService(UnusedTeamPort())
        shouldThrow<IllegalArgumentException> {
            service.create(CreateTeamCommand(1, "팀", null, emptyList(), 10))
        }
    }

    test("팀원 전체 교체는 빈 배열을 허용한다") {
        val expected = TeamView(1, "팀", null, 0, 1, emptyList())
        val port = RecordingTeamPort(expected)
        val result = TeamManagementService(port).replaceMembers(ReplaceTeamMembersCommand(1, 1, 1, emptyList(), 10))
        result shouldBe expected
        port.replaced shouldBe true
    }
})

private open class UnusedTeamPort : TeamManagementPort {
    override fun create(command: CreateTeamCommand): TeamView = error("unused")
    override fun findAll(generationId: Long): List<TeamView> = error("unused")
    override fun find(generationId: Long, teamId: Long): TeamView = error("unused")
    override fun update(command: UpdateTeamCommand): TeamView = error("unused")
    override fun delete(generationId: Long, teamId: Long, actorStaffId: Long) = error("unused")
    override fun findCandidates(generationId: Long, assigned: Boolean?) = error("unused")
    override fun replaceMembers(command: ReplaceTeamMembersCommand): TeamView = error("unused")
}

private class RecordingTeamPort(private val view: TeamView) : UnusedTeamPort() {
    var replaced = false
    override fun replaceMembers(command: ReplaceTeamMembersCommand): TeamView {
        replaced = true
        return view
    }
}
