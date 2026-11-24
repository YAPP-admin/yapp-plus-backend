package backend.yappplus.attendance

/** Public report reason policy; legacy nullable persistence records remain unchanged. */
@JvmInline
value class AttendanceReportReason(val value: String) {
    init {
        require(value.isNotBlank()) { "Attendance report reason must not be blank." }
        require('\u0000' !in value) { "Attendance report reason must not contain NUL." }
        var index = 0
        while (index < value.length) {
            val current = value[index]
            if (current.isHighSurrogate()) {
                require(index + 1 < value.length && value[index + 1].isLowSurrogate()) {
                    "Attendance report reason must contain valid Unicode."
                }
                index += 2
            } else {
                require(!current.isLowSurrogate()) { "Attendance report reason must contain valid Unicode." }
                index++
            }
        }
        require(value.codePointCount(0, value.length) in 2..30) {
            "Attendance report reason must contain 2 to 30 Unicode code points."
        }
    }
}
