package backend.yappplus.config

import backend.yappplus.attendance.application.AttendanceCommandService
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.TransactionRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import java.time.Clock

@Configuration(proxyBeanMethods = false)
@Profile("db")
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
}
