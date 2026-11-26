package backend.yappplus.attendance.application

import backend.yappplus.user.GenerationId

data class DueAttendanceClose(val generationId: GenerationId, val sessionId: Long)

interface AttendanceAutoClosePort {
    fun findDueAttendanceCloses(limit: Int): List<DueAttendanceClose>
    fun closeIfDue(target: DueAttendanceClose): Boolean
}

data class AttendanceAutoCloseResult(val closedCount: Int, val failedCount: Int)

/** Each due session owns its own transaction. Other sessions can still close after a failure. */
class AttendanceAutoCloseService(private val port: AttendanceAutoClosePort) {
    fun closeDue(limit: Int, hasTime: () -> Boolean): AttendanceAutoCloseResult {
        var closed = 0
        var failed = 0
        for (target in port.findDueAttendanceCloses(limit)) {
            if (!hasTime()) break
            try {
                if (port.closeIfDue(target)) closed++
            } catch (_: RuntimeException) {
                failed++
            }
        }
        return AttendanceAutoCloseResult(closed, failed)
    }
}
