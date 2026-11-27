package backend.yappplus.auth.apple

import backend.yappplus.auth.config.OidcProperties
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec

internal class AppleActivationConfigurationTest : FunSpec({
    test("철회와 개인정보 정리 일정이 없으면 Apple 로그인 활성화를 거부한다") {
        val properties = OidcProperties().apply { apple.enabled = true }
        shouldThrow<IllegalStateException> { AppleInfrastructureConfiguration(properties) }
    }

    test("철회와 개인정보 정리 일정이 없으면 Apple 알림 수신 활성화를 거부한다") {
        val properties = OidcProperties().apply { apple.notificationEnabled = true }
        shouldThrow<IllegalStateException> { AppleInfrastructureConfiguration(properties) }
    }
})
