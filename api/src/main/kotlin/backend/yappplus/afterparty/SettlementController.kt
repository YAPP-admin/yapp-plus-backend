package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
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
@Tag(name="User Afterparty Settlement",description="참석자 정산·본인 송금 표시. 실제 금융 이체 없음")
@SecurityRequirement(name="userBearerAuth")
@ApiResponses(
    ApiResponse(responseCode="400",description="INVALID_SETTLEMENT_REQUEST",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
    ApiResponse(responseCode="401",description="AUTHENTICATION_FAILED",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
    ApiResponse(responseCode="403",description="SETTLEMENT_FORBIDDEN",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
    ApiResponse(responseCode="404",description="SETTLEMENT_NOT_FOUND",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
    ApiResponse(responseCode="409",description="SETTLEMENT_VOTING_OPEN(투표 마감 전 신규 정산 후보 조회·사진 예약·생성), SETTLEMENT_REVISION_CONFLICT 또는 SETTLEMENT_FINANCIAL_EDIT_LOCKED",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
    ApiResponse(responseCode="503",description="SETTLEMENT_UNAVAILABLE",content=[Content(mediaType="application/json",schema=Schema(implementation=ErrorResponse::class))]),
)
class SettlementController(private val service:SettlementService,private val photos:SettlementPhotoService) {
    @GetMapping("/api/afterparties/{afterpartyId}/settlement-participants")
    @Operation(summary="정산 대상 선택 후보",description="신규 정산 후보는 뒤풀이에 초대된 승인·미탈퇴 회원이 참석 응답과 관계없이 투표 마감 시각부터 조회할 수 있다. 마감 전 신규 후보 조회는 409 SETTLEMENT_VOTING_OPEN. 본인을 제외한 전체 승인 회원 후보를 userId 오름차순으로 반환한다. generationIds에는 탈퇴하지 않은 전체 소속 기수 ID를 담는다. 기존 cursor를 보내면 레거시 초대 대상 페이지 조회를 이어간다. 기존 정산자는 settlementId로 관리 권한을 사용한다.")
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementCandidatesResponse::class))])
    fun participants(@PathVariable afterpartyId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,
        @RequestParam(required=false)settlementId:Long?,@RequestParam(required=false)cursor:String?):SettlementCandidatesResponse {
        val key="settlement-candidates:$afterpartyId:$userId:$settlementId"
        val page=service.participants(afterpartyId,userId,SettlementCursor.decode(cursor,key)?.second,settlementId)
        return SettlementCandidatesResponse(afterpartyId,settlementId,page.items.map { it.candidateResponse(userId) },SettlementCursor.encode(null,page.nextId,key))
    }
    @PostMapping("/api/afterparties/{afterpartyId}/settlement-images/presign")
    @Operation(summary="정산 사진 업로드 URL",description="신규 정산용 사진 URL은 뒤풀이에 초대된 승인·미탈퇴 회원에게 참석 응답과 관계없이 투표 마감 시각부터 발급한다. 마감 전 신규 정산용 예약은 409 SETTLEMENT_VOTING_OPEN. settlementId를 지정하면 기존 정산의 작성자만 발급받을 수 있다. JPEG/PNG 10MB, SHA-256 체크섬, 5분 PUT URL. 최대 5개 첨부는 정산 저장 시 검증한다.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementPresignRequest::class))])
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementPhotoUploadResponse::class))])
    fun presign(@PathVariable afterpartyId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,@RequestBody body:JsonNode):SettlementPhotoUploadResponse {
        require(body.isObject)
        val settlementId=body["settlementId"]?.takeUnless { it.isNull }?.let { body.requiredLong("settlementId") }
        return photos.presign(afterpartyId,userId,settlementId,body.string("filename"),body.string("contentType"),body.requiredLong("sizeBytes"),body.string("checksumSha256")).response()
    }
    @PostMapping("/api/afterparties/{afterpartyId}/settlements")
    @Operation(summary="정산 생성",description="뒤풀이에 초대된 승인·미탈퇴 회원은 참석 응답과 관계없이 투표 마감 시각부터 증빙 사진을 첨부해 정산을 생성할 수 있다. 마감 전 생성 요청은 409 SETTLEMENT_VOTING_OPEN. 뒤풀이 시작 전에도 가능하며 기존 참석 응답을 유지한다. 본인 제외 승인 회원 대상. recipientUserIds 또는 기존 recipientIds 중 하나 필수. totalAmount/perPersonAmount 독립원문저장·일치검증/분할없음. 생성알림+24h미납리마인드.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementWriteRequest::class))])
    @ApiResponse(responseCode="201",description="생성",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementDetailResponse::class))])
    fun create(@PathVariable afterpartyId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,@RequestBody body:JsonNode):ResponseEntity<SettlementDetailResponse> {
        val result=service.create(afterpartyId,userId,body.settlementInput())
        return ResponseEntity.created(URI.create("/api/afterparties/$afterpartyId/settlements/${result.record.settlementId}")).body(result.response())
    }
    @GetMapping("/api/afterparties/{afterpartyId}/settlements")
    @Operation(
        summary = "본인이 관여하는 정산 목록",
        description = "정산자 또는 유효 정산 대상에 해당하는 정산을 생성 시각·ID 내림차순으로 반환한다. " +
            "기본 페이지 크기는 20건이다. all=true이면 전체 목록과 nextCursor=null을 반환하며 cursor와 함께 보내면 400이다. " +
            "총인원은 정산자와 유효 대상의 합계다. 정산자는 myAmount=0이며 paymentStatus와 목록 계좌 필드는 null이다.",
    )
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementListResponse::class))])
    fun list(
        @PathVariable afterpartyId: Long,
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "이전 응답의 nextCursor. all=true일 때는 생략한다.")
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "본인 관여 정산 전체 조회", schema = Schema(type = "boolean", defaultValue = "false"))
        @RequestParam(defaultValue = "false") all: Boolean,
    ): SettlementListResponse {
        require(!all || cursor == null)
        val key="settlement-list:$afterpartyId:$userId"
        val anchor=SettlementCursor.decode(cursor,key)?.let { SettlementAnchor(requireNotNull(it.first),it.second) }
        val page=service.list(afterpartyId,userId,anchor,all)
        return SettlementListResponse(page.items.map { item -> val account=if(!item.isMe)service.account(item)else null
            SettlementListItemResponse(item.settlementId,afterpartyId,item.creatorId,item.creatorName,item.isMe,item.debtorCount+1,
                if(item.isMe)0 else item.amounts.perPersonAmount,item.paymentStatus,item.bank.takeUnless { item.isMe },account?.number,account?.holder) },
            SettlementCursor.encode(page.nextAnchor?.createdAt,page.nextAnchor?.id,key))
    }
    @GetMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}")
    @Operation(
        summary = "정산 상세",
        description = "정산자와 유효한 송금 대상자는 송금 상태에 관계없이 계좌와 증빙 사진을 조회한다. " +
            "사진은 저장된 첨부 순서로 반환하며 없으면 photos는 빈 배열이다. " +
            "조회할 때마다 UTC 기준 6개월의 보관 기한 안에서 최대 5분 유효한 readUrl을 발급한다. " +
            "보관 기한이 지났거나 남은 시간이 1초 미만이면 readUrl과 expiresAt은 null이다. " +
            "탈퇴, 대상 제거 또는 정산자 비활성으로 권한이 없으면 404다.",
    )
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementDetailResponse::class))])
    fun detail(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long)=service.detail(afterpartyId,settlementId,userId).response()
    @GetMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}/edit")
    @Operation(summary="정산자 수정 원본",description="creator전용 원래금액/계좌/대상/사진/revision. 유효대상만ID반환,사진이만료삭제됐으면새로고침후현재사진목록으로PUT.")
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementDetailResponse::class))])
    fun edit(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long)=service.detail(afterpartyId,settlementId,userId,true).response()
    @PutMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}")
    @Operation(summary="정산 전체 덮어쓰기",description="creator전용·expectedRevision필수.현재PAID한명있으면금융/대상변경409·사진만허용. 동일PUT는revision/시각불변.전원UNPAID복귀후수정가능.유지 대상은 이후 투표 변경과 무관하다. 신규 대상은 승인·미탈퇴 상태여야 한다. recipientUserIds 또는 기존 recipientIds 중 하나 필수.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementUpdateRequest::class))])
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementDetailResponse::class))])
    fun update(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,@RequestBody body:JsonNode)=
        service.update(afterpartyId,settlementId,userId,body.requiredLong("expectedRevision"),body.settlementInput()).response()
    @PutMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}/payment")
    @Operation(summary="본인 송금 완료·미완료 표시",description="debtor본인만PAID/UNPAID,같은값시각유지.실제이체없음.creator는403. UNPAID복귀는그시각24h후리마인드재시작.")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementPaymentRequest::class))])
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementPaymentResponse::class))])
    fun payment(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,@RequestBody body:JsonNode)=
        service.payment(afterpartyId,settlementId,userId,SettlementPaymentStatus.valueOf(body.string("paymentStatus"))).response()
    @GetMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}/summary")
    @Operation(summary="정산자 수금 요약",description="expectedReceivable=perPerson×유효debtorCount,rawtotal과일치불필요.overflow400.납부대상수는정산자제외.")
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementSummaryResponse::class))])
    fun summary(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long):SettlementSummaryResponse {
        val r=service.detail(afterpartyId,settlementId,userId,true).record
        return SettlementSummaryResponse(settlementId,r.amounts.receivable(r.debtorCount),r.amounts.perPersonAmount,r.debtorCount,r.paidCount)
    }
    @GetMapping("/api/afterparties/{afterpartyId}/settlements/{settlementId}/recipients")
    @Operation(summary="정산자 납부 상태별 대상 명단",description="creator전용,필수paymentStatus=PAID/UNPAID,대상ID오름차순20cursor.")
    @ApiResponse(responseCode="200",description="성공",content=[Content(mediaType="application/json",schema=Schema(implementation=SettlementPeopleResponse::class))])
    fun recipients(@PathVariable afterpartyId:Long,@PathVariable settlementId:Long,@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE)userId:Long,
        @RequestParam paymentStatus:SettlementPaymentStatus,@RequestParam(required=false)cursor:String?):SettlementPeopleResponse {
        val key="settlement-recipients:$afterpartyId:$settlementId:$userId:$paymentStatus"
        val page=service.recipients(afterpartyId,settlementId,userId,paymentStatus,SettlementCursor.decode(cursor,key)?.second)
        return SettlementPeopleResponse(afterpartyId,settlementId,page.items.map { it.response(userId) },SettlementCursor.encode(null,page.nextId,key))
    }
    private fun SettlementView.response():SettlementDetailResponse {
        val r=record
        return SettlementDetailResponse(r.settlementId,r.afterpartyId,r.creatorId,r.creatorName,r.isMe,r.amounts.totalAmount,r.amounts.perPersonAmount,
            r.bank,account.number,account.holder,r.debtorCount+1,r.debtorCount,r.paidCount,if(r.isMe)0 else r.amounts.perPersonAmount,r.paymentStatus,
            if(r.isMe)r.recipientIds else emptySet(),r.photos.map { photos.read(it).response() },r.revision,r.createdAt,r.statusChangedAt,
            if(r.isMe)r.recipientUserIds else emptySet())
    }
}
