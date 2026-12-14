package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import tools.jackson.databind.JsonNode
import java.net.URI

@RestController
@Tag(name = "Admin Afterparty", description = "기수 Afterparty 초대·조사 운영")
@SecurityRequirement(name = "staffBearerAuth")
@ApiResponses(
    ApiResponse(responseCode = "400", description = "INVALID_AFTERPARTY_REQUEST", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "404", description = "AFTERPARTY_NOT_FOUND 또는 GENERATION_NOT_FOUND", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "503", description = "AFTERPARTY_UNAVAILABLE", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
)
class AdminAfterpartyController(private val service: AfterpartyService) {
    @GetMapping("/api/admin/generations/{generationId}/afterparties/recipient-count")
    @Operation(summary = "Afterparty 생성 전 초대 대상 수", description = "선택 기수의 승인·비탈퇴 회원 중 5종 역할 복수 선택. 생성 시 다시 계산되므로 미리보기와 결과가 다를 수 있다.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyRecipientCountResponse::class))])
    fun preview(@PathVariable generationId: Long, @RequestParam roles: Set<AfterpartyInvitationRole>) =
        AfterpartyRecipientCountResponse(generationId, roles, service.preview(generationId, roles))

    @PostMapping("/api/admin/generations/{generationId}/afterparties")
    @Operation(summary = "Afterparty 생성", description = "초대 대상·팀명·역할을 생성 시 확정한다. title/content trim, 미래 deadline < startsAt. 날짜 입력은 offset 포함 ISO8601, display는 KST다.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyCreateRequest::class))])
    @ApiResponse(responseCode = "201", description = "생성 성공", headers = [Header(name = "Location", description = "생성된 어드민 Afterparty 상세 경로")], content = [Content(mediaType = "application/json", schema = Schema(implementation = AdminAfterpartyResponse::class))])
    fun create(@PathVariable generationId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long, @RequestBody body: JsonNode): ResponseEntity<AdminAfterpartyResponse> {
        val result = service.create(CreateAfterpartyCommand(generationId, staffId, body.definition())).adminResponse()
        return ResponseEntity.created(URI.create("/api/admin/afterparties/${result.afterpartyId}")).body(result)
    }

    @GetMapping("/api/admin/generations/{generationId}/afterparties")
    @Operation(summary = "Afterparty 목록", description = "UPCOMING: deadline>now, 시작 시각·ID 오름차순. PAST: deadline<=now, 내림차순. 20건 커서. 페이지 사이 변경에 따른 중복/누락 허용.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AdminAfterpartyPageResponse::class))])
    fun list(@PathVariable generationId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long,
        @RequestParam(defaultValue = "UPCOMING") period: AfterpartyPeriod, @RequestParam(required = false) cursor: String?): AdminAfterpartyPageResponse {
        val scope = "admin-list:$staffId:$generationId:$period"
        val page = service.adminList(generationId, period, AfterpartyCursor.list(cursor, scope))
        return AdminAfterpartyPageResponse(page.items.map { it.adminResponse() }, AfterpartyCursor.list(page.nextAnchor, scope))
    }

    @GetMapping("/api/admin/afterparties/{afterpartyId}")
    @Operation(summary = "Afterparty 기본 정보", description = "내용·기수·초대 역할·상태와 대상/응답/참석/불참/미응답 수를 반환한다. 탈퇴 대상은 집계에서 제외한다.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AdminAfterpartyResponse::class))])
    fun detail(@PathVariable afterpartyId: Long) = service.adminDetail(afterpartyId).adminResponse()

    @PatchMapping("/api/admin/afterparties/{afterpartyId}")
    @Operation(summary = "Afterparty 제목·소개 글·하이퍼링크·일정 수정", description = "title/content/startsAt/deadline을 모두 받아 교체하며 생성과 같은 규칙(미래 deadline < startsAt)을 적용한다. hyperlink 생략 시 유지하고 null로 삭제한다. 저장된 시작 시각 전까지 가능하고 이후에는 409다. 마감 후 기한을 늦추면 다시 OPEN이 된다. 초대 범위·대상·응답은 바꾸지 않고 앱 알림을 보내지 않는다. 수정 이력은 저장하지 않는다.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyUpdateRequest::class))])
    @ApiResponse(responseCode = "409", description = "AFTERPARTY_EDIT_CLOSED", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "200", description = "수정 성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AdminAfterpartyResponse::class))])
    fun update(@PathVariable afterpartyId: Long, @RequestBody body: JsonNode) =
        service.update(body.update(afterpartyId)).adminResponse()

    @GetMapping("/api/admin/afterparties/{afterpartyId}/team-responses")
    @Operation(summary = "Afterparty 팀별 응답", description = "생성 당시 소속 기준. STAFF는 운영진, 나머지 팀 미배정은 미배정 그룹. groupId는 TEAM:{teamId}, STAFF, UNASSIGNED이며 가상 그룹의 teamId는 null이다. 대상이 있는 그룹만 반환한다.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyGroupsResponse::class))])
    fun groups(@PathVariable afterpartyId: Long) = AfterpartyGroupsResponse(afterpartyId, service.groups(afterpartyId).map {
        AfterpartyGroupResponse(if (it.kind == AfterpartyGroupKind.TEAM) "TEAM:${it.teamId}" else it.kind.name,
            it.kind, it.teamId, it.name, it.counts.response())
    })

    @GetMapping("/api/admin/afterparties/{afterpartyId}/recipients")
    @Operation(summary = "Afterparty 대상 명단", description = "전체 대상 수와 필터된 20건. 응답 시각·대상 ID 오름차순, 미응답은 뒤에 ID순. 현재 이름/직군, 생성 당시 팀. 페이지 사이 변경에 따른 중복/누락 허용.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyRecipientsResponse::class))])
    fun recipients(@PathVariable afterpartyId: Long, @RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long,
        @RequestParam(defaultValue = "ALL") response: AfterpartyResponseFilter, @RequestParam(required = false) cursor: String?): AfterpartyRecipientsResponse {
        val scope = "admin-recipients:$staffId:$afterpartyId:$response"
        val result = service.recipients(afterpartyId, response, AfterpartyCursor.recipient(cursor, scope))
        return AfterpartyRecipientsResponse(afterpartyId, result.totalCount, result.page.items.map { it.response() }, AfterpartyCursor.recipient(result.page.nextAnchor, scope))
    }

    @PutMapping("/api/admin/afterparties/{afterpartyId}/recipients/{recipientId}/response")
    @Operation(summary = "Afterparty 응답 수동 정정", description = "마감·종료 후에도 가능. UNANSWERED 초기화 시 시각 null. 변경 시 응답 시각 갱신·내부 감사 이력 저장. 동일 값은 시각/이력 보존. 사용자와 최종 저장 응답 우선.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = [Content(mediaType = "application/json", schema = Schema(implementation = AdminAfterpartyResponseRequest::class))])
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyResponseResult::class))])
    fun respond(@PathVariable afterpartyId: Long, @PathVariable recipientId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) staffId: Long, @RequestBody body: JsonNode): AfterpartyResponseResult {
        require(body.isObject)
        return service.adminRespond(afterpartyId, recipientId, staffId, AfterpartyResponse.valueOf(body.string("response"))).response(afterpartyId)
    }
}
