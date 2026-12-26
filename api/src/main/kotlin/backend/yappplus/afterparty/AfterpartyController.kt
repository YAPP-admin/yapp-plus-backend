package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.*
import tools.jackson.databind.JsonNode

@RestController
@Tag(name = "User Afterparty", description = "뒤풀이 조회와 참석 투표")
@SecurityRequirement(name = "userBearerAuth")
@ApiResponses(
    ApiResponse(responseCode = "400", description = "INVALID_AFTERPARTY_REQUEST", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "404", description = "AFTERPARTY_NOT_FOUND: 없거나 열람 권한 없음", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
    ApiResponse(responseCode = "503", description = "AFTERPARTY_UNAVAILABLE", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))]),
)
class AfterpartyController(private val service: AfterpartyService) {
    @GetMapping("/api/afterparties")
    @Operation(summary = "앱 뒤풀이 목록", description = "ALL/OPEN/CLOSED 필터. CLOSED는 ENDED 포함. 뒤풀이 시각·ID 내림차순으로 최대 20건. 커서는 같은 사용자·범위·필터에서 사용한다. 페이지 사이 상태나 조회 권한 변경에 따른 중복·누락을 허용한다.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AppAfterpartyPageResponse::class))])
    fun list(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestParam(defaultValue = "ALL") filter: AfterpartyAppFilter,
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "INVITED는 참석 조사 대상 뒤풀이를 조회한다. SETTLEMENT는 조사 대상 여부와 응답에 관계없이 본인이 유효한 정산의 생성자이거나 현재 납부 대상인 뒤풀이를 조회한다. 납부 완료도 포함하며 기존 정산 접근 권한을 적용한다.")
        @RequestParam(defaultValue = "INVITED") scope: AfterpartyAppScope,
    ): AppAfterpartyPageResponse {
        val cursorScope = when (scope) {
            AfterpartyAppScope.INVITED -> "app-list:$userId:$filter"
            AfterpartyAppScope.SETTLEMENT -> "app-list:$userId:$filter:$scope"
        }
        val page = service.appList(userId, filter, AfterpartyCursor.list(cursor, cursorScope), scope)
        val items = page.items.map { item ->
            val summary = item.summary
            val definition = summary.definition
            AppAfterpartyListItemResponse(
                summary.afterpartyId, definition.title, definition.startsAt, display(definition.startsAt),
                definition.deadline, display(definition.deadline), summary.counts.respondedCount, summary.state, item.response,
            )
        }
        return AppAfterpartyPageResponse(items,
            AfterpartyCursor.list(page.nextAnchor, cursorScope))
    }

    @GetMapping("/api/afterparties/{afterpartyId}")
    @Operation(summary = "Afterparty 상세", description = "상태·본인 응답 포함. 응답 전 attendingCount=null, 참석/불참 응답 후 실제 참석 수 공개. 참석자 명단은 별도 /attendees 커서 API로 조회한다.")
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AppAfterpartyDetailResponse::class))])
    fun detail(@PathVariable afterpartyId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): AppAfterpartyDetailResponse {
        val detail = service.appDetail(afterpartyId, userId)
        val s = detail.summary
        return AppAfterpartyDetailResponse(afterpartyId, s.definition.title, s.definition.content, s.definition.startsAt, display(s.definition.startsAt),
            s.definition.deadline, display(s.definition.deadline), s.state, detail.response,
            s.counts.attendingCount.takeUnless { detail.response == AfterpartyResponse.UNANSWERED }, s.definition.hyperlink)
    }

    @GetMapping("/api/afterparties/{afterpartyId}/attendees")
    @Operation(summary = "Afterparty 참석자 명단", description = "현재 응답이 ATTENDING 또는 NOT_ATTENDING인 초대 대상자만 조회 가능. 마감·종료 후에도 가능. 실제 참석 응답자만 시각·대상 ID 오름차순 20건, 현재 이름·직군/생성 당시 팀/isMe 제공.")
    @ApiResponse(responseCode = "403", description = "AFTERPARTY_RESPONSE_REQUIRED", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyAttendeesResponse::class))])
    fun attendees(@PathVariable afterpartyId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestParam(required = false) cursor: String?): AfterpartyAttendeesResponse {
        val scope = "app-attendees:$userId:$afterpartyId"
        val result = service.attendees(afterpartyId, userId, AfterpartyCursor.recipient(cursor, scope))
        return AfterpartyAttendeesResponse(afterpartyId, result.totalCount, result.page.items.map {
            AfterpartyAttendeeResponse(it.recipientId, it.userId, it.membershipId, it.name, it.teamId, it.teamName, it.position, it.userId == userId)
        }, AfterpartyCursor.recipient(result.page.nextAnchor, scope))
    }

    @PutMapping("/api/afterparties/{afterpartyId}/response")
    @Operation(summary = "Afterparty 참석·불참 투표와 변경", description = "deadline 직전까지만 가능. 같은 값도 마감 이후에는 409. 변경 시 시각 갱신, 동일 값은 보존. 미응답 취소 불가. 마감 전 운영진의 정정도 다시 변경 가능.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyVoteRequest::class))])
    @ApiResponse(responseCode = "409", description = "AFTERPARTY_VOTING_CLOSED", content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))])
    @ApiResponse(responseCode = "200", description = "성공", content = [Content(mediaType = "application/json", schema = Schema(implementation = AfterpartyResponseResult::class))])
    fun respond(@PathVariable afterpartyId: Long, @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody body: JsonNode): AfterpartyResponseResult {
        require(body.isObject)
        val choice = AfterpartyVote.valueOf(body.string("response"))
        return service.respond(afterpartyId, userId, AfterpartyResponse.valueOf(choice.name)).response(afterpartyId)
    }
}
