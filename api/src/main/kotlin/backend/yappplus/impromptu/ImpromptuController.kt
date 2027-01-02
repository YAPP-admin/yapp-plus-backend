package backend.yappplus.impromptu

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.impromptu.application.ImpromptuAlreadyParticipatingException
import backend.yappplus.impromptu.application.ImpromptuCancellationConflictException
import backend.yappplus.impromptu.application.ImpromptuHostCannotCancelException
import backend.yappplus.impromptu.application.ImpromptuCreation
import backend.yappplus.impromptu.application.ImpromptuCreationPort
import backend.yappplus.impromptu.application.ImpromptuEditConflictException
import backend.yappplus.impromptu.application.ImpromptuHostRequiredException
import backend.yappplus.impromptu.ImpromptuRecordDraft
import backend.yappplus.impromptu.InvalidImpromptuRecordException
import backend.yappplus.impromptu.application.ImpromptuParticipantRequiredException
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuReopenConflictException
import backend.yappplus.impromptu.application.ImpromptuRecruitmentClosedException
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import backend.yappplus.impromptu.application.InvalidImpromptuPhotoException
import backend.yappplus.impromptu.application.JoinImpromptu
import backend.yappplus.impromptu.application.JoinImpromptuPort
import backend.yappplus.gathering.application.GatheringPhotoUploadPort
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalAccessService
import backend.yappplus.user.application.MemberApprovalRequiredException
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

internal data class CreateImpromptuRequest(
    @field:Schema(minLength = 1, maxLength = 30) val title: String,
    @field:Schema(minLength = 1, maxLength = 300) val body: String,
    @field:Schema(description = "업로드를 완료한 본인의 사진 예약 참조", requiredMode = Schema.RequiredMode.REQUIRED)
    val thumbnailReference: String,
    @field:Schema(example = "2027-01-02") val startsDate: LocalDate,
    @field:Schema(type = "string", pattern = "^([01][0-9]|2[0-3]):[0-5][0-9]$", example = "18:30", nullable = true)
    val startsTime: String?,
    @field:Schema(example = "2027-01-01") val recruitmentDeadlineDate: LocalDate,
    @field:Schema(type = "string", pattern = "^([01][0-9]|2[0-3]):[0-5][0-9]$", example = "23:59")
    val recruitmentDeadlineTime: String,
    @field:Schema(minimum = "2", maximum = "30") val capacity: Int,
    @field:Schema(nullable = true) val openChatUrl: String?,
) {
    fun toDraft() = ImpromptuDraft(
        title, body, thumbnailReference, startsDate, startsTime?.let(::parseTime), recruitmentDeadlineDate,
        parseTime(recruitmentDeadlineTime), capacity, openChatUrl,
    )
}

internal data class EditImpromptuRequest(
    @field:Schema(minLength = 1, maxLength = 30) val title: String,
    @field:Schema(minLength = 1, maxLength = 300) val body: String,
    @field:Schema(
        description = "생략 또는 null이면 현재 사진 유지. 변경하려면 업로드를 완료한 본인의 사진 예약 참조를 전달한다.",
        types = ["string", "null"],
        nullable = true,
        requiredMode = Schema.RequiredMode.NOT_REQUIRED,
    )
    val thumbnailReference: String? = null,
    @field:Schema(example = "2027-01-02") val startsDate: LocalDate,
    @field:Schema(type = "string", pattern = "^([01][0-9]|2[0-3]):[0-5][0-9]$", example = "18:30", nullable = true)
    val startsTime: String?,
    @field:Schema(example = "2027-01-01") val recruitmentDeadlineDate: LocalDate,
    @field:Schema(type = "string", pattern = "^([01][0-9]|2[0-3]):[0-5][0-9]$", example = "23:59")
    val recruitmentDeadlineTime: String,
    @field:Schema(minimum = "2", maximum = "30") val capacity: Int,
    @field:Schema(nullable = true) val openChatUrl: String?,
) {
    fun toDraft() = ImpromptuDraft(
        title, body, thumbnailReference, startsDate, startsTime?.let(::parseTime), recruitmentDeadlineDate,
        parseTime(recruitmentDeadlineTime), capacity, openChatUrl,
    )
}

private val MINUTE_TIME = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

private fun parseTime(time: String): LocalTime {
    if (!MINUTE_TIME.matches(time)) throw InvalidImpromptuException()
    return LocalTime.parse(time)
}

internal data class ReopenImpromptuRecruitmentRequest(
    @field:Schema(example = "2027-01-01") val recruitmentDeadlineDate: LocalDate,
    @field:Schema(type = "string", pattern = "^([01][0-9]|2[0-3]):[0-5][0-9]$", example = "23:59")
    val recruitmentDeadlineTime: String,
    @param:JsonDeserialize(using = ImpromptuRecruitmentCapacityDeserializer::class)
    @field:Schema(minimum = "2", maximum = "30", requiredMode = Schema.RequiredMode.REQUIRED)
    val capacity: Int,
) {
    fun toRecruitment() = ImpromptuRecruitment(recruitmentDeadlineDate, parseTime(recruitmentDeadlineTime), capacity)
}

internal class ImpromptuRecruitmentCapacityDeserializer : ValueDeserializer<Int>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext): Int {
        val capacity = context.readTree(parser)
        if (!capacity.isIntegralNumber || !capacity.canConvertToInt()) {
            return context.reportInputMismatch(Int::class.java, "capacity must be a JSON integer")
        }
        return capacity.intValue()
    }
}

internal data class CreateImpromptuResponse(val id: Long)

internal data class CreateImpromptuRecordRequest(
    @field:Schema(nullable = true, maxLength = 500) val body: String? = null,
    @field:ArraySchema(minItems = 1, maxItems = 10, uniqueItems = true)
    val photoReferences: List<String?>,
)

internal data class CreateImpromptuRecordResponse(val id: Long)

internal data class ImpromptuThumbnailRequest(
    @field:Schema(allowableValues = ["image/jpeg", "image/png"]) val contentType: String,
    @field:Schema(minimum = "1", maximum = "10485760") val sizeBytes: Long,
    @field:Schema(description = "파일 SHA-256의 표준 Base64 인코딩", minLength = 44, maxLength = 44)
    val checksumSha256: String,
)

internal data class ImpromptuThumbnailResponse(
    val reference: String,
    val uploadUrl: String,
    val uploadHeaders: Map<String, String>,
    val uploadExpiresAt: Instant,
    val reservationExpiresAt: Instant,
)

@RestController
@RequestMapping("/api/impromptus")
@SecurityRequirement(name = "userBearerAuth")
@ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
@ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
@ApiResponse(responseCode = "503", description = "IMPROMPTU_UNAVAILABLE 또는 MEMBER_APPROVAL_CHECK_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
internal class ImpromptuController(
    private val creation: ImpromptuCreation,
    private val participation: JoinImpromptu,
) {
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "번개 생성", description = "COM-04·MEM-05. 마감은 미래여야 하며 시작 시각까지 허용한다. 시작 시간이 없으면 번개 날짜의 다음 날 00:00 전까지 허용한다. 모든 입력 시각은 한국 시간이다.")
    @ApiResponse(responseCode = "201", description = "번개 생성 및 방장 참여 등록 완료",
        content = [Content(schema = Schema(implementation = CreateImpromptuResponse::class))])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST 또는 INVALID_IMPROMPTU_PHOTO",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun create(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody request: CreateImpromptuRequest,
    ) = CreateImpromptuResponse(creation.create(UserId(userId), request.toDraft()))

    @PutMapping("/{impromptuId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "방장의 번개 수정", description = "COM-04·MEM-05·NOTI-02. 요청의 최종 값으로 저장한다. thumbnailReference를 생략하거나 null로 전달하면 현재 사진을 유지한다. startsTime·openChatUrl을 생략하거나 null로 전달하면 지운다. 모집 마감 후 시작 전에는 이름·내용·대표 사진·오픈카톡 링크만 바꿀 수 있다.")
    @ApiResponse(responseCode = "204", description = "수정 완료", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST 또는 INVALID_IMPROMPTU_PHOTO", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_HOST_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "409", description = "IMPROMPTU_EDIT_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun edit(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @PathVariable impromptuId: String,
        @RequestBody request: EditImpromptuRequest,
    ) {
        creation.edit(UserId(userId), parseId(impromptuId), request.toDraft())
    }

    @PutMapping("/{impromptuId}/recruitment/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "방장의 번개 수동 모집 마감", description = "COM-04·MEM-05. 예정 마감 전 수동 마감한다. 예정 마감 전 재요청은 최초 수동 마감 시각을 유지한다.")
    @ApiResponse(responseCode = "204", description = "마감 완료 또는 예정 마감 전 같은 방장의 재요청", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_HOST_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "409", description = "IMPROMPTU_RECRUITMENT_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    fun closeRecruitment(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
    ) {
        creation.closeRecruitment(UserId(userId), parseId(impromptuId))
    }

    @PutMapping("/{impromptuId}/recruitment/reopen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "방장의 번개 추가 모집", description = "COM-04·MEM-05. 마감된 공개 번개를 시작 전에 다시 연다. 마감은 한국 시간 기준 미래이며, 시작 시각 이하 또는 시작 시간이 미정이면 개최일 다음 날 00:00 미만이다.")
    @ApiResponse(responseCode = "204", description = "추가 모집 시작", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_HOST_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "409", description = "IMPROMPTU_REOPEN_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun reopenRecruitment(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
        @RequestBody request: ReopenImpromptuRecruitmentRequest,
    ) {
        creation.reopenRecruitment(UserId(userId), parseId(impromptuId), request.toRecruitment())
    }

    @ExceptionHandler(ImpromptuReopenConflictException::class)
    fun reopenConflict(e: ImpromptuReopenConflictException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.IMPROMPTU_REOPEN_CONFLICT, e.message)

    @PostMapping("/{id}/participants")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "번개 참여", description = "COM-04·MEM-05. 가입 승인된 미탈퇴 회원이 본인을 등록한다. 정원은 참고용이며, 모집 마감 시각부터 참여할 수 없다.")
    @ApiResponse(responseCode = "204", description = "참여 완료", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "409", description = "IMPROMPTU_ALREADY_PARTICIPATING 또는 IMPROMPTU_RECRUITMENT_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    fun join(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable("id") impromptuId: String,
    ) {
        participation.join(UserId(userId), parseId(impromptuId))
    }

    @ExceptionHandler(ImpromptuAlreadyParticipatingException::class)
    fun alreadyParticipating(e: ImpromptuAlreadyParticipatingException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.IMPROMPTU_ALREADY_PARTICIPATING, e.message)

    @ExceptionHandler(ImpromptuRecruitmentClosedException::class)
    fun recruitmentClosed(e: ImpromptuRecruitmentClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.IMPROMPTU_RECRUITMENT_CLOSED, e.message)

    @DeleteMapping("/{impromptuId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "방장의 번개 삭제", description = "COM-04·MEM-05. 모집 중·마감·지난 번개를 삭제할 수 있다. 같은 방장이 재요청하면 최초 삭제 시각을 유지하고 204를 반환한다.")
    @ApiResponse(responseCode = "204", description = "삭제 완료 또는 같은 방장의 재요청", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_HOST_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    fun delete(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
    ) {
        creation.delete(UserId(userId), parseId(impromptuId))
    }

    @DeleteMapping("/{impromptuId}/participants/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "내 번개 참여 취소", description = "COM-04·MEM-05. 방장이 아닌 현재 참여자가 모집 마감 및 시작 전에 자신의 참여를 취소한다. 취소 시 해당 번개에 작성한 본인의 기록을 삭제한다.")
    @ApiResponse(responseCode = "204", description = "참여 취소 완료", content = [Content()])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_HOST_CANNOT_CANCEL", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "409", description = "IMPROMPTU_CANCELLATION_CONFLICT", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    fun cancelParticipation(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
    ) {
        creation.cancelParticipation(UserId(userId), parseId(impromptuId))
    }

    @ExceptionHandler(ImpromptuHostCannotCancelException::class)
    fun hostCannotCancel(e: ImpromptuHostCannotCancelException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.IMPROMPTU_HOST_CANNOT_CANCEL, e.message)

    @ExceptionHandler(ImpromptuCancellationConflictException::class)
    fun cancellationConflict(e: ImpromptuCancellationConflictException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.IMPROMPTU_CANCELLATION_CONFLICT, e.message)

    private fun parseId(value: String): Long =
        value.toLongOrNull()?.takeIf { it > 0 } ?: throw InvalidImpromptuException()

    @ExceptionHandler(ImpromptuNotFoundException::class)
    fun notFound(e: ImpromptuNotFoundException) = error(HttpStatus.NOT_FOUND, ApiErrorCode.IMPROMPTU_NOT_FOUND, e.message)

    @ExceptionHandler(ImpromptuHostRequiredException::class)
    fun hostRequired(e: ImpromptuHostRequiredException) = error(HttpStatus.FORBIDDEN, ApiErrorCode.IMPROMPTU_HOST_REQUIRED, e.message)

    @ExceptionHandler(ImpromptuEditConflictException::class)
    fun editConflict(e: ImpromptuEditConflictException) = error(HttpStatus.CONFLICT, ApiErrorCode.IMPROMPTU_EDIT_CONFLICT, e.message)

    @PostMapping("/thumbnail-images/presign")
    @Operation(summary = "번개 대표 사진 업로드 예약", description = "서명 헤더를 포함해 PUT한 뒤, 생성 요청에 reference를 전달한다. PUT URL은 5분, 예약은 1시간 유효하다.")
    @ApiResponse(responseCode = "200", description = "업로드 예약",
        content = [Content(schema = Schema(implementation = ImpromptuThumbnailResponse::class))])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST 또는 INVALID_IMPROMPTU_PHOTO",
        content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun presign(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody request: ImpromptuThumbnailRequest,
    ): ImpromptuThumbnailResponse {
        val upload = creation.reserve(UserId(userId), GatheringPhotoUploadSpec(
            request.contentType, request.sizeBytes, request.checksumSha256,
        ))
        return ImpromptuThumbnailResponse(
            upload.reference, upload.uploadUrl, upload.uploadHeaders, upload.uploadExpiresAt, upload.reservationExpiresAt,
        )
    }

    @PostMapping("/{impromptuId}/record-photos/presign")
    @Operation(summary = "번개 기록 사진 업로드 예약", description = "현재 참여자가 사진마다 호출한다. PUT URL은 5분, 사용자와 번개에 귀속되는 예약은 1시간 유효하다.")
    @ApiResponse(responseCode = "200", description = "업로드 예약", content = [Content(schema = Schema(implementation = ImpromptuThumbnailResponse::class))])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST 또는 INVALID_IMPROMPTU_PHOTO", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_PARTICIPANT_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun presignRecordPhoto(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
        @RequestBody request: ImpromptuThumbnailRequest,
    ): ImpromptuThumbnailResponse {
        val upload = creation.reserveRecordPhoto(
            UserId(userId), parseId(impromptuId),
            GatheringPhotoUploadSpec(request.contentType, request.sizeBytes, request.checksumSha256),
        )
        return ImpromptuThumbnailResponse(
            upload.reference, upload.uploadUrl, upload.uploadHeaders, upload.uploadExpiresAt, upload.reservationExpiresAt,
        )
    }

    @PostMapping("/{impromptuId}/records")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "번개 기록 등록", description = "COM-04·MEM-05. 방장을 포함한 현재 참여자가 일정과 관계없이 사진 1~10장과 선택 본문을 등록한다. 사진은 요청 배열 순서로 저장한다.")
    @ApiResponse(responseCode = "201", description = "기록 등록 완료", content = [Content(schema = Schema(implementation = CreateImpromptuRecordResponse::class))])
    @ApiResponse(responseCode = "400", description = "INVALID_IMPROMPTU_REQUEST 또는 INVALID_IMPROMPTU_PHOTO", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 IMPROMPTU_PARTICIPANT_REQUIRED", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "404", description = "IMPROMPTU_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()])
    fun createRecord(
        @Parameter(hidden = true) @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(type = "integer", format = "int64", minimum = "1"))
        @PathVariable impromptuId: String,
        @RequestBody request: CreateImpromptuRecordRequest,
    ) = CreateImpromptuRecordResponse(
        creation.createRecord(UserId(userId), parseId(impromptuId), ImpromptuRecordDraft(request.body, request.photoReferences)),
    )

    @ExceptionHandler(ImpromptuParticipantRequiredException::class)
    fun participantRequired(e: ImpromptuParticipantRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.IMPROMPTU_PARTICIPANT_REQUIRED, e.message)

    @ExceptionHandler(InvalidImpromptuException::class, InvalidImpromptuRecordException::class, HttpMessageNotReadableException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_IMPROMPTU_REQUEST, "Invalid impromptu request.")

    @ExceptionHandler(InvalidImpromptuPhotoException::class)
    fun invalidPhoto(e: InvalidImpromptuPhotoException) =
        error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_IMPROMPTU_PHOTO, e.message)

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(e: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, e.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(e: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, e.message)

    @ExceptionHandler(ImpromptuUnavailableException::class)
    fun unavailable(e: ImpromptuUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.IMPROMPTU_UNAVAILABLE, e.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

@Configuration(proxyBeanMethods = false)
internal class ImpromptuConfiguration {
    @Bean
    fun joinImpromptu(persistence: JoinImpromptuPort, approval: MemberApprovalAccessService) =
        JoinImpromptu(persistence, approval)

    @Bean
    fun impromptuCreation(
        persistence: ImpromptuCreationPort,
        approval: MemberApprovalAccessService,
        photos: GatheringPhotoUploadPort,
        clock: Clock,
    ) = ImpromptuCreation(persistence, approval, photos, clock)
}
