package backend.yappplus.user

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UserTest {
    @Test
    fun `전화번호는 E164 형식이어야 한다`() {
        assertFailsWith<IllegalArgumentException> {
            PhoneNumber("010-1234-5678")
        }
    }

    @Test
    fun `이름은 비어 있을 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            user(name = " ")
        }
    }

    @Test
    fun `카카오와 애플만 OIDC 제공자로 사용할 수 있다`() {
        assertEquals(setOf(OidcProvider.KAKAO, OidcProvider.APPLE), OidcProvider.entries.toSet())
    }

    @Test
    fun `OIDC subject는 비어 있을 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            OidcSubject(" ")
        }
    }

    @Test
    fun `OIDC 이메일은 유효한 형식이어야 한다`() {
        assertFailsWith<IllegalArgumentException> {
            OidcEmail("invalid-email")
        }
    }

    @Test
    fun `OIDC 이메일 없이도 사용자를 생성할 수 있다`() {
        val user = user(oidcEmail = null)

        assertNull(user.oidcEmail)
    }

    private fun user(
        name: String = "테스트 회원",
        oidcEmail: OidcEmail? = OidcEmail("member@privaterelay.appleid.com"),
    ) = User(
        name = name,
        phoneNumber = PhoneNumber("+821012345678"),
        oidcProvider = OidcProvider.APPLE,
        oidcSubject = OidcSubject("apple-subject"),
        oidcEmail = oidcEmail,
    )
}
