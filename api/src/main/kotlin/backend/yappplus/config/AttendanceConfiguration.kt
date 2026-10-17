package backend.yappplus.config

import backend.yappplus.attendance.application.AttendanceCommandService
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.attendance.application.AttendanceReportCommandService
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AdminAttendanceService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class AttendanceConfiguration {
    @Bean
    fun attendanceCommandService(
        attendanceCommandPort: AttendanceCommandPort,
        transactionRunner: TransactionRunner,
        attendanceCodeGenerator: AttendanceCodeGenerator,
    ): AttendanceCommandService = AttendanceCommandService(
        attendanceCommandPort = attendanceCommandPort,
        transactionRunner = transactionRunner,
        attendanceCodeGenerator = attendanceCodeGenerator,
        clock = Clock.systemUTC(),
    )

    @Bean
    fun attendanceReportCommandService(
        port: AttendanceReportCommandPort,
        transactionRunner: TransactionRunner,
    ): AttendanceReportCommandService = AttendanceReportCommandService(port, transactionRunner, Clock.systemUTC())

    @Bean
    fun adminAttendanceService(port: AdminAttendancePort): AdminAttendanceService = AdminAttendanceService(port)
}
