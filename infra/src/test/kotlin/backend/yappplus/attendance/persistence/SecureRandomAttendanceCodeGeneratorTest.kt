package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceCode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.shouldNotBe

class SecureRandomAttendanceCodeGeneratorTest : FunSpec({
    test("생성 코드는 네 자리 범위이며 제외한 현재 코드와 다르다") {
        val generator = SecureRandomAttendanceCodeGenerator()
        val excluded = AttendanceCode(5_000)

        repeat(10_000) {
            val generated = generator.generate(excluded)
            generated.value.shouldBeBetween(1_000, 9_999)
            generated shouldNotBe excluded
        }
    }
})
