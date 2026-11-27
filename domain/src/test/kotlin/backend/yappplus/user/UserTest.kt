package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe

class UserTest : FunSpec({
    test("전화번호는 E164 형식이어야 한다") {
        shouldThrow<IllegalArgumentException> {
            PhoneNumber("010-1234-5678")
        }
    }

    test("이름은 비어 있을 수 없다") {
        shouldThrow<IllegalArgumentException> {
            User(
                name = " ",
                phoneNumber = PhoneNumber("+821012345678"),
                oidcProvider = OidcProvider.APPLE,
                oidcSubject = OidcSubject("apple-subject"),
                oidcEmail = null,
            )
        }
    }

    test("이름은 100자까지 허용하고 101자는 거부한다") {
        UserName("가".repeat(100)).value.length shouldBe 100
        shouldThrow<IllegalArgumentException> { UserName("가".repeat(101)) }
    }

    test("카카오, 애플, 구글을 OIDC 제공자로 사용할 수 있다") {
        OidcProvider.entries shouldContainExactlyInAnyOrder setOf(
            OidcProvider.KAKAO,
            OidcProvider.APPLE,
            OidcProvider.GOOGLE,
        )
    }

    test("OIDC 주체 식별자는 비어 있을 수 없다") {
        shouldThrow<IllegalArgumentException> {
            OidcSubject(" ")
        }
    }

    test("OIDC 이메일은 유효한 형식이어야 한다") {
        shouldThrow<IllegalArgumentException> {
            OidcEmail("invalid-email")
        }
    }

    test("OIDC 이메일 없이도 사용자를 생성할 수 있다") {
        val user = aUser(oidcEmail = null)

        user.oidcEmail shouldBe null
    }
})
