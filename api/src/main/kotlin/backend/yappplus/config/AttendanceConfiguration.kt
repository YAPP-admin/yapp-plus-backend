package backend.yappplus.config

import backend.yappplus.attendance.application.AttendanceCommandService
import backend.yappplus.attendance.application.port.AttendanceCodeGenerator
import backend.yappplus.attendance.application.port.AttendanceCommandPort
import backend.yappplus.attendance.application.port.AttendanceEventWritePort
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.attendance.application.AttendanceReportCommandService
import backend.yappplus.attendance.application.AttendanceReportQueryPort
import backend.yappplus.attendance.application.AttendanceReportQueryService
import backend.yappplus.attendance.application.AttendanceReportEditPort
import backend.yappplus.attendance.application.AttendanceReportEditService
import backend.yappplus.attendance.application.AttendanceReportCommandPort
import backend.yappplus.attendance.application.AttendanceAutoClosePort
import backend.yappplus.attendance.application.AttendanceAutoCloseService
import backend.yappplus.attendance.application.AdminAttendancePort
import backend.yappplus.attendance.application.AdminAttendanceService
import backend.yappplus.attendance.application.TeamAttendancePhotoService
import backend.yappplus.attendance.application.TeamPhotoPort
import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.attendance.application.AttendanceScoreQueryPort
import backend.yappplus.attendance.application.AttendanceScoreQueryService
import backend.yappplus.attendance.application.AttendanceHistoryQueryPort
import backend.yappplus.attendance.application.AttendanceHistoryService
import backend.yappplus.attendance.application.AdminAttendanceStatisticsQueryPort
import backend.yappplus.attendance.application.AdminAttendanceStatisticsService
import backend.yappplus.attendance.application.AdminAttendanceDetailQueryPort
import backend.yappplus.attendance.application.AdminAttendanceDetailService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import backend.yappplus.attendance.application.UserTeamPhotoQueryPort
import backend.yappplus.attendance.application.UserTeamPhotoQueryService
import backend.yappplus.attendance.application.UserTeamMembersQueryPort
import backend.yappplus.attendance.application.UserTeamMembersQueryService
import backend.yappplus.attendance.application.CurrentWeekTeamPhotoProgressService
import backend.yappplus.attendance.application.TeamPhotoProgressQueryPort
import backend.yappplus.session.application.CurrentWeekSessionQueryPort
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class AttendanceConfiguration {
    @Bean
    fun attendanceCommandService(
        attendanceCommandPort: AttendanceCommandPort,
        transactionRunner: TransactionRunner,
        attendanceCodeGenerator: AttendanceCodeGenerator,
        attendanceEventWritePort: AttendanceEventWritePort,
    ): AttendanceCommandService = AttendanceCommandService(
        attendanceCommandPort = attendanceCommandPort,
        transactionRunner = transactionRunner,
        attendanceCodeGenerator = attendanceCodeGenerator,
        attendanceEventWritePort = attendanceEventWritePort,
        clock = Clock.systemUTC(),
    )

    @Bean
    fun attendanceReportCommandService(
        port: AttendanceReportCommandPort,
        transactionRunner: TransactionRunner,
    ): AttendanceReportCommandService = AttendanceReportCommandService(port, transactionRunner)

    @Bean
    fun attendanceReportEditService(port: AttendanceReportEditPort): AttendanceReportEditService =
        AttendanceReportEditService(port)

    @Bean
    fun attendanceReportQueryService(port: AttendanceReportQueryPort): AttendanceReportQueryService =
        AttendanceReportQueryService(port)

    @Bean
    fun attendanceAutoCloseService(port: AttendanceAutoClosePort): AttendanceAutoCloseService = AttendanceAutoCloseService(port)

    @Bean
    fun adminAttendanceService(port: AdminAttendancePort): AdminAttendanceService = AdminAttendanceService(port)

    @Bean
    fun userTeamMembersQueryService(port: UserTeamMembersQueryPort): UserTeamMembersQueryService =
        UserTeamMembersQueryService(port)

    @Bean
    fun currentWeekTeamPhotoProgressService(
        sessions: CurrentWeekSessionQueryPort,
        progress: TeamPhotoProgressQueryPort,
        clock: Clock,
    ): CurrentWeekTeamPhotoProgressService = CurrentWeekTeamPhotoProgressService(sessions, progress, clock)

    @Bean
    fun userTeamPhotoQueryService(port: UserTeamPhotoQueryPort, storage: TeamPhotoStoragePort, clock: Clock): UserTeamPhotoQueryService =
        UserTeamPhotoQueryService(port, storage, clock)

    @Bean
    fun teamAttendancePhotoService(port: TeamPhotoPort, storage: TeamPhotoStoragePort, transactionRunner: TransactionRunner): TeamAttendancePhotoService =
        TeamAttendancePhotoService(port, storage, transactionRunner, Clock.systemUTC())

    @Bean
    fun attendanceScoreQueryService(port: AttendanceScoreQueryPort): AttendanceScoreQueryService =
        AttendanceScoreQueryService(port, Clock.systemUTC())

    @Bean
    fun attendanceHistoryService(port: AttendanceHistoryQueryPort): AttendanceHistoryService =
        AttendanceHistoryService(port, Clock.systemUTC())

    @Bean
    fun adminAttendanceStatisticsService(port: AdminAttendanceStatisticsQueryPort): AdminAttendanceStatisticsService =
        AdminAttendanceStatisticsService(port)

    @Bean
    fun adminAttendanceDetailService(port: AdminAttendanceDetailQueryPort): AdminAttendanceDetailService =
        AdminAttendanceDetailService(port)
}
