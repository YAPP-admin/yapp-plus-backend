package backend.yappplus.auth.apple

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

internal class AppleRevokeJobAdapterTest : FunSpec({
    test("만료 큐 등록이 실패해도 철회와 개인정보 정리를 수행한다") {
        val steps = mutableListOf<String>()
        val failure = IllegalStateException("enqueue")
        val adapter = AppleRevokeJobAdapter(
            enqueueExpired = { steps += "enqueue"; throw failure },
            dispatch = { steps += "dispatch"; 1 },
            cleanup = { steps += "cleanup"; 1 },
            unresolved = { 0 },
            enabled = true,
        )
        shouldThrow<IllegalStateException> { adapter.runOnce() } shouldBe failure
        steps.shouldContainExactly("enqueue", "dispatch", "cleanup")
    }

    test("철회와 정리가 모두 실패하면 먼저 발생한 오류에 후속 오류를 보존한다") {
        val primary = IllegalStateException("dispatch")
        val cleanup = IllegalStateException("cleanup")
        val adapter = AppleRevokeJobAdapter(
            enqueueExpired = { 0 },
            dispatch = { throw primary },
            cleanup = { throw cleanup },
            unresolved = { 0 },
            enabled = true,
        )
        shouldThrow<IllegalStateException> { adapter.runOnce() } shouldBe primary
        primary.suppressed.toList().shouldContainExactly(cleanup)
    }
})
