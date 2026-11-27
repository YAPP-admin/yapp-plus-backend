package backend.yappplus.member

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.application.AdminMemberAnchor
import backend.yappplus.member.application.AdminMemberChange
import backend.yappplus.member.application.AdminMemberConflictException
import backend.yappplus.member.application.AdminMemberDetail
import backend.yappplus.member.application.AdminMemberFilter
import backend.yappplus.member.application.AdminMemberGenerationNotFoundException
import backend.yappplus.member.application.AdminMemberIneligibleException
import backend.yappplus.member.application.AdminMemberItem
import backend.yappplus.member.application.AdminMemberManagementService
import backend.yappplus.member.application.AdminMemberNotFoundException
import backend.yappplus.member.application.AdminMemberPersistenceException
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.AttendanceScoreInconsistentException
import backend.yappplus.member.application.AdminMemberTeamOption
import backend.yappplus.member.application.AdminPreviousActivity
import backend.yappplus.member.application.CorrectAdminMemberCommand
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import tools.jackson.databind.JsonNode
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64

data class AdminPreviousActivityResponse(val generationNumber: Int, val status: MembershipStatus, val position: Position?)
data class AdminMemberItemResponse(
    val memberId: Long, val membershipId: Long, val name: String, val position: Position?,
    val status: MembershipStatus, val previousActivities: List<AdminPreviousActivityResponse>,
    val attendanceScore: Int?, val signedUpDate: String, val teamName: String?,
)
data class AdminMemberListResponse(val items: List<AdminMemberItemResponse>, val nextCursor: String?)
data class AdminMemberChangeResponse(val field: String, val before: String?, val after: String?,
    val changedByStaffId: Long, val changedAt: Instant)
data class AdminMemberDetailResponse(
    val memberId: Long, val membershipId: Long, val name: String, val position: Position?,
    val status: MembershipStatus, val previousActivities: List<AdminPreviousActivityResponse>,
    val attendanceScore: Int?, val signedUpDate: String, val teamName: String?,
    val phoneNumber: String?, val revision: Long, val changes: List<AdminMemberChangeResponse>,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val generationId: Long,
)
data class AdminMemberTeamOptionResponse(val teamId: Long, val name: String, val playerMemberCount: Int)
enum class AdminMemberUpdateStatus(val membershipStatus: MembershipStatus) {
    PLAYER(MembershipStatus.PLAYER),
    OB(MembershipStatus.OB),
    COMPLETED_MEMBER(MembershipStatus.COMPLETED_MEMBER),
    STAFF(MembershipStatus.STAFF),
    DEFERRED(MembershipStatus.DEFERRED),
}

private const val INVALID_MEMBER_UPDATE_STATUS =
    "status는 PLAYER, OB, COMPLETED_MEMBER, STAFF, DEFERRED 중 하나여야 합니다."

data class AdminMemberUpdateRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val position: Position?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED,
        description = "PLAYER(활동회원), OB(정회원), COMPLETED_MEMBER(수료회원), STAFF(앱 운영진), DEFERRED(유예회원). WITHDRAWN은 요청할 수 없으며 STAFF는 독립 관리자 계정 권한과 다르다.")
    val status: AdminMemberUpdateStatus,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val expectedRevision: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, minimum = "1",
        description = "다른 기수이면 기존 소속을 보존하고 새 소속을 추가한다. 생략/null/동일 값이면 기존 소속을 정정한다.")
    val targetGenerationId: Long? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, minLength = 1, maxLength = 100,
        description = "생략하면 유지, 입력하면 모든 기수와 앱 프로필의 공통 이름을 변경한다. null/공백은 허용하지 않는다.")
    val name: String = "",
)

class InvalidAdminMemberCursorException : RuntimeException("Invalid member cursor.")

@RestController
@RequestMapping("/api/admin/generations/{generationId}")
@Tag(name = "Admin Members", description = "기수별 회원 조회·상태/Position 정정·새 기수 소속 추가·전역 이름 수정")
@SecurityRequirement(name = "staffBearerAuth")
class AdminMemberManagementController(private val service: AdminMemberManagementService) {
    @GetMapping("/members")
    @Operation(summary = "기수 회원 목록", description = "승인되고 탈퇴하지 않은 회원. 이름은 완전 일치, 필터는 AND. 가입 시각·회원 ID 역순, 20개 커서 페이지. 출석 점수는 해당 기수 PLAYER 이력이 없으면 null.")
    @ApiResponses(value = [ApiResponse(responseCode = "200", description = "조회 성공"), ApiResponse(responseCode = "400", description = "필터 또는 커서 오류"), ApiResponse(responseCode = "401", description = "Staff 인증 실패"), ApiResponse(responseCode = "404", description = "기수 없음")])
    fun list(@PathVariable generationId: Long, @RequestParam(required = false) name: String?,
        @RequestParam(required = false) position: Position?, @RequestParam(required = false) teamId: Long?,
        @RequestParam(required = false) cursor: String?): AdminMemberListResponse {
        val filter = AdminMemberFilter(name, position, teamId)
        val anchor = cursor?.let { decodeCursor(it, generationId, filter) }
        val page = service.list(generationId, filter, anchor)
        return AdminMemberListResponse(page.items.map(AdminMemberItem::toResponse),
            page.nextAnchor?.let { encodeCursor(it, generationId, filter) })
    }

    @GetMapping("/members/{memberId}")
    @Operation(summary = "기수 회원 상세", description = "목록 정보, 전화번호, 수정 revision과 필드별 정정 이력을 조회한다.")
    @ApiResponses(value = [ApiResponse(responseCode = "200", description = "조회 성공"), ApiResponse(responseCode = "401", description = "Staff 인증 실패"), ApiResponse(responseCode = "404", description = "기수 또는 회원 없음")])
    fun detail(@PathVariable generationId: Long, @PathVariable memberId: Long): AdminMemberDetailResponse =
        service.detail(generationId, memberId).toResponse()

    @GetMapping("/member-team-options")
    @Operation(summary = "회원 필터용 Team 목록", description = "활성 Team별 현재 PLAYER 수를 조회한다. 0명 Team도 포함한다.")
    @ApiResponses(value = [ApiResponse(responseCode = "200", description = "조회 성공"), ApiResponse(responseCode = "401", description = "Staff 인증 실패"), ApiResponse(responseCode = "404", description = "기수 없음")])
    fun teamOptions(@PathVariable generationId: Long): List<AdminMemberTeamOptionResponse> =
        service.teamOptions(generationId).map(AdminMemberTeamOption::toResponse)

    @PutMapping("/members/{memberId}")
    @Operation(summary = "회원 정보 정정과 새 기수 활동 추가", description = "position/status/expectedRevision은 필수다. targetGenerationId가 다르면 기존 소속을 보존하고 팀 미배정·revision 0인 새 소속을 추가하며 대상 기수 상세를 반환한다. 이미 대상 소속이 있으면 WITHDRAWN을 포함해 409다. 선택적 name은 모든 기수의 공통 이름을 변경하고 모든 기존 소속 revision을 각 1회 올린다. 이름은 생략 시 유지하며 null/공백/100자 초과는 400이다. 이름이 같으면 no-op이다. WITHDRAWN 정정/복원은 지원하지 않는다.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = [Content(schema = Schema(implementation = AdminMemberUpdateRequest::class))])
    @ApiResponses(value = [ApiResponse(responseCode = "200", description = "수정 성공"), ApiResponse(responseCode = "400", description = "필수 필드 또는 값 오류"), ApiResponse(responseCode = "401", description = "Staff 인증 실패"), ApiResponse(responseCode = "404", description = "기수 또는 회원 없음"), ApiResponse(responseCode = "409", description = "stale revision 또는 수정 불가 상태")])
    fun correct(@PathVariable generationId: Long, @PathVariable memberId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long, @RequestBody body: JsonNode): AdminMemberDetailResponse {
        require(body.isObject && body.has("position") && body.hasNonNull("status") && body.hasNonNull("expectedRevision")) {
            "position, status and expectedRevision are required."
        }
        val position = body["position"].let { if (it.isNull) null else Position.valueOf(it.asText()) }
        val statusNode = body["status"]
        require(statusNode.isString) { INVALID_MEMBER_UPDATE_STATUS }
        val rawStatus = statusNode.stringValue()
        val status = AdminMemberUpdateStatus.entries.firstOrNull { it.name == rawStatus }?.membershipStatus
            ?: throw IllegalArgumentException(INVALID_MEMBER_UPDATE_STATUS)
        val revision = body["expectedRevision"].takeIf { it.isIntegralNumber }?.longValue()
            ?: throw IllegalArgumentException("expectedRevision must be an integer.")
        val target = body["targetGenerationId"]?.let { node ->
            if (node.isNull) null else {
                require(node.isIntegralNumber) { "targetGenerationId must be an integer." }
                node.asText().toLongOrNull() ?: throw IllegalArgumentException("targetGenerationId is out of range.")
            }
        }
        val name = if (body.has("name")) {
            val node = body["name"]
            require(node != null && node.isString) { "name must be a non-null string." }
            node.stringValue().also { value ->
                require('\u0000' !in value && StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                    "name must be representable as PostgreSQL UTF-8 text."
                }
            }
        } else null
        return service.correct(CorrectAdminMemberCommand(generationId, memberId, position, status, revision,
            actorStaffId, target, name)).toResponse()
    }

    @ExceptionHandler(AdminMemberGenerationNotFoundException::class, AdminMemberNotFoundException::class)
    fun notFound(e: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse(if (e is AdminMemberGenerationNotFoundException) "GENERATION_NOT_FOUND" else "MEMBER_NOT_FOUND", e.message))

    @ExceptionHandler(AdminMemberConflictException::class, AdminMemberIneligibleException::class)
    fun conflict(e: RuntimeException): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse(if (e is AdminMemberConflictException) "MEMBER_UPDATE_CONFLICT" else "MEMBER_UPDATE_INELIGIBLE", e.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(e: IllegalArgumentException): ResponseEntity<ErrorResponse> = ResponseEntity.badRequest().body(ErrorResponse("INVALID_MEMBER_REQUEST", e.message))

    @ExceptionHandler(InvalidAdminMemberCursorException::class)
    fun invalidCursor(e: InvalidAdminMemberCursorException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_MEMBER_CURSOR", e.message))

    @ExceptionHandler(AttendanceScoreInconsistentException::class)
    fun inconsistent(e: AttendanceScoreInconsistentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("ATTENDANCE_SCORE_INCONSISTENT", e.message))

    @ExceptionHandler(AdminMemberPersistenceException::class, AttendancePersistenceException::class)
    fun unavailable(e: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("MEMBER_DATA_UNAVAILABLE", e.message))
}

private val SEOUL = ZoneId.of("Asia/Seoul")
private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy.MM.dd")
private fun AdminMemberItem.toResponse() = AdminMemberItemResponse(memberId, membershipId, name, position, status,
    previousActivities.map(AdminPreviousActivity::toResponse), attendanceScore,
    signedUpAt.atZone(SEOUL).format(DATE_FORMAT), teamName)
private fun AdminPreviousActivity.toResponse() = AdminPreviousActivityResponse(generationNumber, status, position)
private fun AdminMemberDetail.toResponse(): AdminMemberDetailResponse = item.toResponse().let {
    AdminMemberDetailResponse(it.memberId, it.membershipId, it.name, it.position, it.status, it.previousActivities,
        it.attendanceScore, it.signedUpDate, it.teamName, phoneNumber, revision,
        changes.map(AdminMemberChange::toResponse), generationId)
}
private fun AdminMemberChange.toResponse() = AdminMemberChangeResponse(field, before, after, changedByStaffId, changedAt)
private fun AdminMemberTeamOption.toResponse() = AdminMemberTeamOptionResponse(teamId, name, playerMemberCount)

private fun filterDigest(generationId: Long, filter: AdminMemberFilter): String {
    val canonical = listOf(generationId.toString(), filter.name ?: "", filter.position?.name ?: "", filter.teamId?.toString() ?: "")
        .joinToString("|") { "${it.length}:$it" }
    return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
private fun encodeCursor(anchor: AdminMemberAnchor, generationId: Long, filter: AdminMemberFilter): String {
    val payload = "v1|$generationId|${filterDigest(generationId, filter)}|${anchor.signedUpAt.epochSecond}|${anchor.signedUpAt.nano}|${anchor.memberId}"
    return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(StandardCharsets.UTF_8))
}
private fun decodeCursor(cursor: String, generationId: Long, filter: AdminMemberFilter): AdminMemberAnchor {
    try {
        require(cursor.length in 1..512)
        val parts = String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split('|')
        require(parts.size == 6 && parts[0] == "v1" && parts[1].toLong() == generationId && parts[2] == filterDigest(generationId, filter))
        val at = Instant.ofEpochSecond(parts[3].toLong(), parts[4].toLong())
        val id = parts[5].toLong()
        require(id > 0 && at <= Instant.now())
        return AdminMemberAnchor(at, id)
    } catch (_: RuntimeException) {
        throw InvalidAdminMemberCursorException()
    }
}
