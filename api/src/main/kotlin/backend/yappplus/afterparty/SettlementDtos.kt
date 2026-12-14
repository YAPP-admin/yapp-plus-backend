package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.ArraySchema
import tools.jackson.databind.JsonNode
import java.time.Instant
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.security.MessageDigest

/** Account data is intentionally never included by generated toString. */
class SettlementWriteRequest(
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED) val bank:SettlementBank,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,description="앞자리 0을 보존하는 숫자·하이픈 문자열, trim 후1~50자") val accountNumber:String,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,description="trim 후1~100코드포인트") val accountHolder:String,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,minimum="1",format="int64",description="클라이언트 원문 총액. 인당금액과 일치 검증하지 않음") val totalAmount:Long,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,minimum="1",format="int64",description="클라이언트 원문 인당금액. 서버 분할계산 없음") val perPersonAmount:Long,
    @field:Schema(description="기존 초대 대상 ID. recipientUserIds와 동시에 보낼 수 없음") val recipientIds:Set<Long>?,
    @field:ArraySchema(maxItems=5,arraySchema=Schema(requiredMode=Schema.RequiredMode.REQUIRED)) val imageIds:List<Long>,
    @field:Schema(description="정산 대상 userId. recipientIds와 둘 중 하나를 반드시 입력") val recipientUserIds:Set<Long>?,
)
class SettlementUpdateRequest(
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED) val bank:SettlementBank,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,description="앞자리0 보존 문자열,trim후1~50자") val accountNumber:String,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,description="trim후1~100코드포인트") val accountHolder:String,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,minimum="1",format="int64") val totalAmount:Long,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,minimum="1",format="int64") val perPersonAmount:Long,
    @field:Schema(description="기존 초대 대상 ID. recipientUserIds와 동시에 보낼 수 없음") val recipientIds:Set<Long>?,
    @field:ArraySchema(maxItems=5,arraySchema=Schema(requiredMode=Schema.RequiredMode.REQUIRED)) val imageIds:List<Long>,
    @field:Schema(description="정산 대상 userId. recipientIds와 둘 중 하나를 반드시 입력") val recipientUserIds:Set<Long>?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,minimum="0",format="int64") val expectedRevision:Long,
)
data class SettlementPresignRequest(val filename:String,val contentType:String,val sizeBytes:Long,val checksumSha256:String,
    @field:Schema(nullable=true,description="기존 정산 수정이면 지정. 해당 creator만 허용") val settlementId:Long?=null)
data class SettlementPaymentRequest(@field:Schema(requiredMode=Schema.RequiredMode.REQUIRED)val paymentStatus:SettlementPaymentStatus)
data class SettlementListItemResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val settlementId: Long,
    val afterpartyId: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val creatorUserId: Long,
    val creatorName: String,
    @get:com.fasterxml.jackson.annotation.JsonProperty("isMe") @get:Schema(name="isMe",requiredMode=Schema.RequiredMode.REQUIRED)val isMe:Boolean,
    val participantCount: Int,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "항상 포함되는 원 단위 정수. 정산자는 0, 송금 대상자는 perPersonAmount")
    val myAmount: Long,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val paymentStatus:SettlementPaymentStatus?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val bank:SettlementBank?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val accountNumber:String?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val accountHolder:String?)
data class SettlementListResponse(val items:List<SettlementListItemResponse>,@field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val nextCursor:String?)
class SettlementDetailResponse(val settlementId:Long,val afterpartyId:Long,val creatorUserId:Long,val creatorName:String,
    @get:com.fasterxml.jackson.annotation.JsonProperty("isMe") @get:Schema(name="isMe",requiredMode=Schema.RequiredMode.REQUIRED)val isMe:Boolean,
    val totalAmount:Long,val perPersonAmount:Long,val bank:SettlementBank,val accountNumber:String,val accountHolder:String,
    val participantCount:Int,val debtorCount:Int,val paidCount:Int,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "항상 포함되는 원 단위 정수. 정산자는 0, 송금 대상자는 perPersonAmount")
    val myAmount: Long,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val paymentStatus:SettlementPaymentStatus?,
    val recipientIds:Set<Long>,val photos:List<SettlementPhotoResponse>,val revision:Long,val createdAt:Instant,
    @field:Schema(description = "본인의 현재 송금 상태 시각(UTC). 정산자는 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val statusChangedAt: Instant?,
    val recipientUserIds: Set<Long>)
data class SettlementSummaryResponse(
    val settlementId: Long,
    val expectedReceivableAmount: Long,
    val perPersonAmount: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val debtorCount: Int,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val paidCount: Int,
)
data class SettlementPeopleResponse(val afterpartyId:Long,@field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val settlementId:Long?,
    val items:List<SettlementPersonResponse>,@field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true)val nextCursor:String?)
data class SettlementPhotoResponse(val imageId:Long,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val readUrl:String?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val expiresAt:Instant?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val retentionExpiresAt:Instant?)
data class SettlementPersonResponse(
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true,description="후보의 기존 초대 대상 ID(미초대자는 null). 납부 명단에서는 정산 대상 행 ID") val recipientId:Long?,val userId:Long,val membershipId:Long,val name:String,
    @get:com.fasterxml.jackson.annotation.JsonProperty("isMe") @get:Schema(name="isMe",requiredMode=Schema.RequiredMode.REQUIRED) val isMe:Boolean,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val teamId:Long?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val teamName:String?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val position:Position?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val paymentStatus:SettlementPaymentStatus?,
    @field:Schema(requiredMode=Schema.RequiredMode.REQUIRED,nullable=true) val statusChangedAt:Instant?)
internal fun SettlementPerson.response(actorId:Long)=SettlementPersonResponse(recipientId,userId,membershipId,name,userId==actorId,teamId,teamName,position,paymentStatus,statusChangedAt)
data class SettlementCandidateResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "기존 초대 대상 ID. 미초대자는 null")
    val recipientId: Long?,
    val userId: Long,
    val membershipId: Long,
    val name: String,
    @get:com.fasterxml.jackson.annotation.JsonProperty("isMe")
    @get:Schema(name = "isMe", requiredMode = Schema.RequiredMode.REQUIRED)
    val isMe: Boolean,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val teamId: Long?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val teamName: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val position: Position?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val paymentStatus: SettlementPaymentStatus?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val statusChangedAt: Instant?,
    @field:ArraySchema(
        arraySchema = Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "탈퇴하지 않은 전체 소속 기수의 ID. 중복 없이 ID 오름차순"),
        schema = Schema(type = "integer", format = "int64"),
    )
    val generationIds: List<Long>,
)

data class SettlementCandidatesResponse(
    val afterpartyId: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val settlementId: Long?,
    val items: List<SettlementCandidateResponse>,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val nextCursor: String?,
)

internal fun SettlementPerson.candidateResponse(actorId: Long) = SettlementCandidateResponse(
    recipientId, userId, membershipId, name, userId == actorId, teamId, teamName, position,
    paymentStatus, statusChangedAt, generationIds,
)

internal fun SettlementPhotoRead.response()=SettlementPhotoResponse(imageId,readUrl,expiresAt,retentionExpiresAt)
data class SettlementPhotoUploadResponse(val imageId:Long,val uploadUrl:String,val signedHeaders:Map<String,String>,val expiresAt:Instant)
data class SettlementPaymentResponse(val settlementId:Long,val recipientId:Long,val paymentStatus:SettlementPaymentStatus,val statusChangedAt:Instant)
internal fun SettlementPhotoUpload.response()=SettlementPhotoUploadResponse(imageId,uploadUrl,signedHeaders,expiresAt)
internal fun SettlementPaymentResult.response()=SettlementPaymentResponse(settlementId,recipientId,paymentStatus,statusChangedAt)
internal fun JsonNode.requiredLong(name:String):Long {
    val node=get(name)?.takeIf { it.isIntegralNumber }?:throw IllegalArgumentException("Integer required.")
    return node.asText().toLongOrNull()?:throw IllegalArgumentException("Integer out of range.")
}
internal fun JsonNode.ids(name:String):List<Long> {
    val node=get(name)?.takeIf { it.isArray }?:throw IllegalArgumentException("Array required.")
    val result=(0 until node.size()).map { i -> val item=node[i];require(item.isIntegralNumber);item.asText().toLongOrNull()?.takeIf { it>0 }?:throw IllegalArgumentException("Invalid identifier.") }
    require(result.distinct().size==result.size)
    return result
}
internal fun JsonNode.settlementInput():SettlementInput {
    require(isObject)
    val useUserIds = has("recipientUserIds")
    require(useUserIds != has("recipientIds"))
    return SettlementInput(SettlementBank.valueOf(string("bank")),SettlementAccount(string("accountNumber").trim(),string("accountHolder").trim()),
        SettlementAmounts(requiredLong("totalAmount"),requiredLong("perPersonAmount")),if (useUserIds) emptySet() else ids("recipientIds").toSet(),ids("imageIds"),
        if (useUserIds) ids("recipientUserIds").toSet() else null)
}
internal object SettlementCursor {
    private fun scope(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
    fun encode(time:Instant?,id:Long?,binding:String):String?=id?.let { Base64.getUrlEncoder().withoutPadding().encodeToString("1|${scope(binding)}|${time?:"null"}|$id".toByteArray()) }
    fun decode(raw:String?,binding:String):Pair<Instant?,Long>?=raw?.let {
        require(it.length in 1..512)
        val p=String(Base64.getUrlDecoder().decode(it),StandardCharsets.UTF_8).split('|')
        require(p.size==4 && p[0]=="1" && p[1]==scope(binding))
        val time=p[2].takeUnless { it=="null" }?.let(Instant::parse)
        require(time==null || (time.atOffset(java.time.ZoneOffset.UTC).year in 1..9999 && time.nano%1000==0))
        val id=p[3].toLong();require(id>0);time to id
    }
}
