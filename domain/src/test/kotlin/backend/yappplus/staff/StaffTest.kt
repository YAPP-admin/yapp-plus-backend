package backend.yappplus.staff

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class StaffTest : FunSpec({
    test("운영진 로그인 아이디는 비어 있을 수 없다") {
        shouldThrow<IllegalArgumentException> { StaffLoginId(" ") }
    }

    test("운영진 로그인 아이디는 대소문자를 그대로 보존한다") {
        StaffLoginId("YappStaff").value shouldBe "YappStaff"
    }

    test("운영진 표시명은 얍 운영진으로 고정한다") {
        Staff(loginId = StaffLoginId("staff-1")).displayName shouldBe "얍 운영진"
        shouldThrow<IllegalArgumentException> {
            Staff(loginId = StaffLoginId("staff-1"), displayName = "다른 이름")
        }
    }
})
