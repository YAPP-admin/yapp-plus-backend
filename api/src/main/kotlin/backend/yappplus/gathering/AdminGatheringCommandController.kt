package backend.yappplus.gathering

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.AdminGatheringCommands
import backend.yappplus.gathering.application.GatheringCommandPort
import backend.yappplus.gathering.application.GatheringDeletionConflictException
import backend.yappplus.gathering.application.GatheringNotActiveException
import backend.yappplus.gathering.application.GatheringMemberCategory
import backend.yappplus.gathering.application.GatheringMembershipClosedException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringParticipantIneligibleException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.gathering.application.GatheringThumbnailUploads
import backend.yappplus.gathering.application.InvalidGatheringPostWriteException
import backend.yappplus.gathering.application.InvalidGatheringTargetException
import backend.yappplus.user.UserId
import com.fasterxml.jackson.annotation.JsonCreator
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Configuration(proxyBeanMethods = false)
internal class AdminGatheringCommandConfiguration {
    @Bean
    fun adminGatheringCommands(port: GatheringCommandPort) = AdminGatheringCommands(port)
}

internal enum class AdminGatheringMemberCategory {
    PLAYER, ACTIVE_STAFF, FORMER_STAFF, OB, COMPLETED_MEMBER;

    companion object {
        @JvmStatic
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        fun fromJson(value: JsonNode): AdminGatheringMemberCategory {
            require(value.isString) { "Member category must be a string." }
            return valueOf(value.stringValue())
        }
    }
}

internal data class AdminGatheringTargetRequest(
    @field:Schema(description = "중복 없는 참여 대상 기수 ID. 하나 이상")
    val generationIds: List<Long?>,
    @field:Schema(description = "중복 없는 참여 대상 회원 분류. 하나 이상")
    val memberCategories: List<AdminGatheringMemberCategory?>,
)

internal data class PresignGatheringThumbnailRequest(
    @field:Schema(maxLength = 255)
    val filename: String,
    @field:Schema(allowableValues = ["image/jpeg", "image/png"])
    val contentType: String,
    @field:Schema(minimum = "1", maximum = "10485760")
    val sizeBytes: Long,
    @field:Schema(description = "파일의 SHA-256 체크섬을 Base64로 인코딩한 값")
    val checksumSha256: String,
)

internal data class PresignGatheringThumbnailResponse(
    @field:Schema(description = "업로드 성공 후 thumbnailReference에 전달할 객체 키")
    val imageKey: String,
    val uploadUrl: String,
    val signedHeaders: Map<String, String>,
    val expiresAt: Instant,
)

internal data class AdminGatheringUpdateRequest(
    @field:Schema(minimum = "1", description = "가입 승인·미탈퇴 모임장 사용자 ID")
    val leaderUserId: Long,
    @field:Schema(maxLength = 30)
    val title: String,
    val description: String? = null,
    val openChatUrl: String? = null,
    val thumbnailReference: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    @field:Schema(description = "모임장을 제외한 최초 멤버 ID. 한 명 이상")
    val memberUserIds: List<Long?>,
)

internal data class AdminGatheringCreateRequest(
    @field:Schema(minimum = "1", description = "가입 승인·미탈퇴 모임장 사용자 ID")
    val leaderUserId: Long,
    @field:Schema(maxLength = 30)
    val title: String,
    val description: String? = null,
    val openChatUrl: String? = null,
    val thumbnailReference: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    @field:Schema(description = "모임장을 제외한 최초 멤버 ID. 한 명 이상")
    val memberUserIds: List<Long?>,
    val participationTarget: AdminGatheringTargetRequest,
)

internal data class AdminGatheringCreatedTarget(
    val generationIds: List<Long>,
    val memberCategories: List<AdminGatheringMemberCategory>,
)

internal data class AdminGatheringCreatedResponse(
    val gatheringId: Long,
    val participationTarget: AdminGatheringCreatedTarget,
)

@RestController
@Tag(name = "Admin Gathering")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminGatheringCommandController(
    private val commands: AdminGatheringCommands,
    private val thumbnails: GatheringThumbnailUploads,
) {
    @PostMapping("/api/admin/gatherings/thumbnail-images/presign")
    @Operation(
        summary = "소모임 대표 이미지 업로드 URL 발급",
        description = "소모임 등록 전 5분 유효한 PUT URL을 발급한다. signedHeaders와 파일을 전송한 후 imageKey를 thumbnailReference로 사용한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "업로드 URL 발급 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun presignThumbnail(@RequestBody request: PresignGatheringThumbnailRequest): PresignGatheringThumbnailResponse {
        val spec = GatheringPhotoUploadSpec(request.contentType, request.sizeBytes, request.checksumSha256)
        val upload = thumbnails.presign(request.filename, spec)
        return PresignGatheringThumbnailResponse(upload.reference, upload.uploadUrl, upload.uploadHeaders, upload.uploadExpiresAt)
    }

    @ExceptionHandler(GatheringPhotoUnavailableException::class)
    fun photoUnavailable(ex: GatheringPhotoUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_PHOTO_UNAVAILABLE, ex.message)

    @PostMapping("/api/admin/gatherings")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "어드민 소모임 생성", description = "COM-03·MEM-05. 모임장과 최초 멤버를 함께 등록한다. 현재 기수가 참여 대상이면 종료일은 기수 종료일 이하여야 한다.")
    @ApiResponses(
        ApiResponse(responseCode = "201", description = "소모임과 참여 대상 저장 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "422", description = "GATHERING_PARTICIPANT_INELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun create(@RequestBody request: AdminGatheringCreateRequest): AdminGatheringCreatedResponse {
        val target = request.participationTarget
        val generations = target.generationIds.map { it ?: throw InvalidGatheringTargetException() }
        val categories = target.memberCategories.map { it ?: throw InvalidGatheringTargetException() }
        val definition = GatheringDefinition(
            positiveUserId(request.leaderUserId), request.title, request.description.orEmpty(), request.thumbnailReference,
            null, request.startDate.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), request.endDate, request.openChatUrl,
        )
        val members = request.memberUserIds.map { positiveUserId(it ?: throw InvalidGatheringTargetException()) }
        val gathering = commands.create(definition, generations, categories.map { GatheringMemberCategory.valueOf(it.name) }, members)
        return AdminGatheringCreatedResponse(gathering.id, AdminGatheringCreatedTarget(generations.sorted(), categories.sorted()))
    }

    @PostMapping("/api/admin/gatherings/{gatheringId}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "어드민 소모임 종료", description = "COM-03·ADM-01. 활동 중인 소모임을 종료한다. 이미 종료되었으면 그대로 성공한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "종료 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_NOT_ACTIVE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun end(@PathVariable gatheringId: Long) {
        if (gatheringId <= 0) throw InvalidGatheringTargetException()
        commands.end(gatheringId)
    }

    @DeleteMapping("/api/admin/gatherings/{gatheringId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "어드민 소모임 삭제", description = "COM-03·ADM-01. 인증 글 작성 이력이 없는 소모임만 삭제한다. 삭제한 인증 글도 작성 이력에 포함한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "삭제 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_DELETE_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun delete(@PathVariable gatheringId: Long) {
        if (gatheringId <= 0) throw InvalidGatheringTargetException()
        commands.delete(gatheringId)
    }

    @DeleteMapping("/api/admin/gatherings/{gatheringId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "어드민 소모임 멤버 제외", description = "COM-03·MEM-05. 모임장 포함 최소 2명을 유지하며 멤버를 제외한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "멤버 제외 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_MEMBERSHIP_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun removeMember(@PathVariable gatheringId: Long, @PathVariable userId: Long) {
        if (gatheringId <= 0) throw InvalidGatheringTargetException()
        commands.removeMember(gatheringId, positiveUserId(userId))
    }

    @PutMapping("/api/admin/gatherings/{gatheringId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "어드민 소모임 수정", description = "COM-03·MEM-05. 기본 정보와 명단 전체를 교체한다. 활동 시작 후 시작일은 고정한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "수정 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_MEMBERSHIP_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "422", description = "GATHERING_PARTICIPANT_INELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun update(@PathVariable gatheringId: Long, @RequestBody request: AdminGatheringUpdateRequest) {
        if (gatheringId <= 0) throw InvalidGatheringTargetException()
        val definition = GatheringDefinition(
            positiveUserId(request.leaderUserId), request.title, request.description.orEmpty(), request.thumbnailReference,
            null, request.startDate.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), request.endDate, request.openChatUrl,
        )
        val members = request.memberUserIds.map { positiveUserId(it ?: throw InvalidGatheringTargetException()) }
        commands.update(gatheringId, definition, members)
    }

    @PutMapping("/api/admin/gatherings/{gatheringId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "어드민 소모임 멤버 추가", description = "COM-03·MEM-05. 시작 전 또는 활동 중에 대상 회원을 추가한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "추가 성공 또는 이미 참여 중"),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_MEMBERSHIP_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "422", description = "GATHERING_PARTICIPANT_INELIGIBLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun addMember(@PathVariable gatheringId: Long, @PathVariable userId: Long) {
        if (gatheringId <= 0) throw InvalidGatheringTargetException()
        commands.addMember(gatheringId, positiveUserId(userId))
    }

    @ExceptionHandler(
        InvalidGatheringTargetException::class, InvalidGatheringDefinitionException::class,
        InvalidGatheringPostWriteException::class,
        HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class,
    )
    fun invalid() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering request.")

    @ExceptionHandler(GatheringParticipantIneligibleException::class)
    fun ineligible(ex: GatheringParticipantIneligibleException) =
        error(HttpStatus.UNPROCESSABLE_CONTENT, ApiErrorCode.GATHERING_PARTICIPANT_INELIGIBLE, ex.message)

    @ExceptionHandler(GatheringNotFoundException::class)
    fun missing(ex: GatheringNotFoundException) = error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, ex.message)

    @ExceptionHandler(GatheringNotActiveException::class)
    fun inactive(ex: GatheringNotActiveException) = error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_NOT_ACTIVE, ex.message)

    @ExceptionHandler(GatheringDeletionConflictException::class)
    fun deletionConflict(ex: GatheringDeletionConflictException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_DELETE_CONFLICT, ex.message)

    @ExceptionHandler(GatheringMembershipClosedException::class)
    fun closed(ex: GatheringMembershipClosedException) = error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_MEMBERSHIP_CLOSED, ex.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable() = error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, "Gathering persistence failed.")

    private fun positiveUserId(id: Long): UserId {
        if (id <= 0) throw InvalidGatheringTargetException()
        return UserId(id)
    }

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}
