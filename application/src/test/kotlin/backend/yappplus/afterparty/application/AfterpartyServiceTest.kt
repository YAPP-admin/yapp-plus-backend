package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.*
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy

class AfterpartyServiceTest : BehaviorSpec({
    given("페이지 크기와 수정 주체를 검증하는 서비스") {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val port = Proxy.newProxyInstance(AfterpartyPort::class.java.classLoader, arrayOf(AfterpartyPort::class.java)) { _, method, args ->
            calls += method.name to args.orEmpty().toList()
            when (method.name) {
                "preview" -> 3
                "appList", "adminList" -> AfterpartyPage<AfterpartySummary, AfterpartyListAnchor>(emptyList(), null)
                "respond", "adminRespond" -> AfterpartySavedResponse(2, AfterpartyResponse.ATTENDING, null)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as AfterpartyPort
        val service = AfterpartyService(port)
        `when`("목록 조회를 위임하면") {
            then("고정 20건과 사용자·기수·필터를 port에 전달한다") {
                service.appList(1, AfterpartyAppFilter.CLOSED, null).items shouldBe emptyList()
                calls.last() shouldBe ("appList" to listOf(1L, AfterpartyAppFilter.CLOSED, null, 20))
                service.adminList(5, AfterpartyPeriod.PAST, null)
                calls.last() shouldBe ("adminList" to listOf(5L, AfterpartyPeriod.PAST, null, 20))
                service.preview(5, setOf(AfterpartyInvitationRole.STAFF)) shouldBe 3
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
