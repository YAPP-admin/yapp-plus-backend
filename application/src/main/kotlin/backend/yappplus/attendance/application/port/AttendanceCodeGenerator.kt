package backend.yappplus.attendance.application.port

import backend.yappplus.attendance.AttendanceCode

fun interface AttendanceCodeGenerator {
    fun generate(excluding: AttendanceCode?): AttendanceCode
}
