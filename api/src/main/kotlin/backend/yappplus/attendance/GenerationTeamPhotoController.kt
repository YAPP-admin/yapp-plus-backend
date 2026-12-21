package backend.yappplus.attendance

import backend.yappplus.attendance.application.GenerationTeamPhotoQueryPort
import backend.yappplus.attendance.application.GenerationTeamPhotoQueryService
import backend.yappplus.attendance.application.TeamPhotoNotEligibleException
import backend.yappplus.attendance.application.TeamPhotoStorageException
import backend.yappplus.attendance.application.TeamPhotoStoragePort
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.Instant

data class GenerationTeamPhotosResponse(val sessions: List<GenerationTeamPhotoSessionResponse>)

data class GenerationTeamPhotoSessionResponse(
    val sessionId: Long,
    val title: String,
    val startsAt: Instant,
    val photos: List<GenerationTeamPhotoResponse>,
)

data class GenerationTeamPhotoResponse(
    val photoId: Long,
    val teamId: Long,
    val teamName: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val approvedAt: Instant?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "최대 5분 버전 고정 URL. 삭제 또는 보관 만료 시 null.")
    val imageUrl: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val imageUrlExpiresAt: Instant?,
)

@Configuration(proxyBeanMethods = false)
internal class GenerationTeamPhotoConfiguration {
    @Bean
    fun generationTeamPhotoQueryService(port: GenerationTeamPhotoQueryPort, storage: TeamPhotoStoragePort, clock: Clock) =
        GenerationTeamPhotoQueryService(port, storage, clock)
}

@RestController
@SecurityRequirement(name = "userBearerAuth")
@Tag(name = "Team Attendance Photos")
internal class GenerationTeamPhotoController(private val service: GenerationTeamPhotoQueryService) {
    @GetMapping("/api/generations/{generationId}/team-attendance-photos")
    @Operation(
        summary = "현재 활동 기수의 팀 세션별 승인 사진 모아보기",
        description = "해당 기수의 승인된 PLAYER·STAFF만 조회한다. 시작한 TEAM 세션을 시작 최신순으로, 운영진이 최종 승인한 사진을 승인 최신순으로 제공한다. 승인 사진이 없으면 세션 제목과 photos: []를 반환한다.",
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공", headers = [
            Header(name = "Cache-Control", schema = Schema(type = "string", allowableValues = ["no-store"])),
        ]),
        ApiResponse(responseCode = "400", description = "INVALID_REQUEST"),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "403", description = "TEAM_PHOTO_NOT_ELIGIBLE"),
        ApiResponse(responseCode = "503", description = "TEAM_PHOTO_STORAGE_FAILED"),
    ])
    fun find(
        @PathVariable @Schema(minimum = "1") generationId: Long,
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
    ): ResponseEntity<GenerationTeamPhotosResponse> {
        if (generationId <= 0) throw InvalidGenerationTeamPhotoRequest()
        val sessions = service.find(generationId, UserId(userId)).map { session ->
            val photos = session.photos.map { view ->
                val photo = view.record
                GenerationTeamPhotoResponse(photo.photoId, photo.teamId, photo.teamName, photo.approvedAt, view.image?.url, view.image?.expiresAt)
            }
            GenerationTeamPhotoSessionResponse(session.sessionId, session.title, session.startsAt, photos)
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(GenerationTeamPhotosResponse(sessions))
    }

    @ExceptionHandler(InvalidGenerationTeamPhotoRequest::class, MethodArgumentTypeMismatchException::class)
    fun invalid() = failure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "A positive generation ID is required.")

    @ExceptionHandler(TeamPhotoNotEligibleException::class)
    fun forbidden() = failure(HttpStatus.FORBIDDEN, "TEAM_PHOTO_NOT_ELIGIBLE", "Active generation player or staff membership is required.")

    @ExceptionHandler(TeamPhotoStorageException::class)
    fun unavailable() = failure(HttpStatus.SERVICE_UNAVAILABLE, "TEAM_PHOTO_STORAGE_FAILED", "Team photo query is unavailable.")

    private fun failure(status: HttpStatus, code: String, message: String) =
        ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(ErrorResponse(code, message))

    private class InvalidGenerationTeamPhotoRequest : RuntimeException()
}
