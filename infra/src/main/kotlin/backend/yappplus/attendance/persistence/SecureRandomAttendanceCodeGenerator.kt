package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceCode
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.security.SecureRandom

@Component
@Profile("db")
internal class SecureRandomAttendanceCodeGenerator : AttendanceCodeGenerator {
    private val secureRandom = SecureRandom()

    override fun generate(excluding: AttendanceCode?): AttendanceCode {
        if (excluding == null) {
            return AttendanceCode(secureRandom.nextInt(CODE_COUNT) + MIN_CODE)
        }

        val candidate = secureRandom.nextInt(CODE_COUNT - 1) + MIN_CODE
        return AttendanceCode(
            if (candidate >= excluding.value) candidate + 1 else candidate,
        )
    }

    private companion object {
        const val MIN_CODE = 1_000
        const val CODE_COUNT = 9_000
    }
}
