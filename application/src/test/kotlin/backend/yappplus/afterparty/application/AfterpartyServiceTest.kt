package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy
import java.time.Instant

class AfterpartyServiceTest : BehaviorSpec({
    given("페이지 크기와 수정 주체를 검증하는 서비스") {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val port = Proxy.newProxyInstance(AfterpartyPort::class.java.classLoader, arrayOf(AfterpartyPort::class.java)) { _, method, args ->
            calls += method.name to args.orEmpty().toList()
            when (method.name) {
                "preview" -> 3
                "appList" -> AfterpartyPage<AfterpartyAppListItem, AfterpartyListAnchor>(emptyList(), null)
                "adminList" -> AfterpartyPage<AfterpartySummary, AfterpartyListAnchor>(emptyList(), null)
                "respond", "adminRespond" -> AfterpartySavedResponse(2, AfterpartyResponse.ATTENDING, null)
                "update" -> (args.orEmpty()[0] as UpdateAfterpartyCommand).let {
                    AfterpartySummary(it.afterpartyId, 1, 1, AfterpartyDefinition(it.title, it.content, it.startsAt, it.deadline,
                        setOf(AfterpartyInvitationRole.PLAYER)), AfterpartyState.OPEN, AfterpartyCounts(0, 0, 0))
                }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as AfterpartyPort
        val service = AfterpartyService(port)
        `when`("목록 조회를 위임하면") {
            then("고정 20건과 사용자·기수·필터를 port에 전달한다") {
                service.appList(1, AfterpartyAppFilter.CLOSED, null).items shouldBe emptyList()
                calls.last() shouldBe ("appList" to listOf(1L, AfterpartyAppFilter.CLOSED, null, 20, AfterpartyAppScope.INVITED))
                service.appList(1, AfterpartyAppFilter.ALL, null, AfterpartyAppScope.SETTLEMENT)
                calls.last() shouldBe ("appList" to listOf(1L, AfterpartyAppFilter.ALL, null, 20, AfterpartyAppScope.SETTLEMENT))
                service.adminList(5, AfterpartyPeriod.PAST, null)
                calls.last() shouldBe ("adminList" to listOf(5L, AfterpartyPeriod.PAST, null, 20))
                service.preview(5, setOf(AfterpartyInvitationRole.STAFF)) shouldBe 3
            }
        }
        `when`("제목·소개 글·일정 수정을 위임하면") {
            then("양수 ID만 허용하고 명령을 그대로 port에 전달한다") {
                val deadline = Instant.parse("2035-01-02T09:00:00Z")
                val command = UpdateAfterpartyCommand(7, "새 제목", "새 내용", deadline.plusSeconds(3600), deadline)
                shouldThrow<IllegalArgumentException> { command.copy(afterpartyId = 0) }
                service.update(command).definition.startsAt shouldBe deadline.plusSeconds(3600)
                calls.last() shouldBe ("update" to listOf(command))
            }
        }
        `when`("식별자 또는 사용자 응답이 올바르지 않으면") {
            then("port 호출 전에 거절하고 운영진 초기화와 구분한다") {
                shouldThrow<IllegalArgumentException> { service.appList(0, AfterpartyAppFilter.ALL, null) }
                shouldThrow<IllegalArgumentException> { service.preview(1, emptySet()) }
                shouldThrow<IllegalArgumentException> { service.respond(1, 1, AfterpartyResponse.UNANSWERED) }
                shouldThrow<IllegalArgumentException> { service.adminRespond(1, -1, 1, AfterpartyResponse.ATTENDING) }
                service.adminRespond(1, 2, 3, AfterpartyResponse.UNANSWERED)
                calls.last().first shouldBe "adminRespond"
            }
        }
    }
})
