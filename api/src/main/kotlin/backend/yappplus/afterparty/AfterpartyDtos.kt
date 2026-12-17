package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.ArraySchema
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import tools.jackson.databind.JsonNode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/** Offset timestamps are the write contract; display strings are always Korean time. */
data class AfterpartyCreateRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, description = "trim 후 코드포인트 1~50자, 한 줄") val title: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, description = "trim 후 코드포인트 1~2000자") val content: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, type = "string", format = "date-time", description = "offset 포함 ISO8601, 미래 시각") val startsAt: OffsetDateTime,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, type = "string", format = "date-time", description = "미래 시각, startsAt보다 이전") val deadline: OffsetDateTime,
    @field:ArraySchema(minItems = 1, uniqueItems = true, arraySchema = Schema(requiredMode = Schema.RequiredMode.REQUIRED), schema = Schema(implementation = AfterpartyInvitationRole::class)) val invitationRoles: Set<AfterpartyInvitationRole>,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, format = "uri",
        description = "앞뒤 공백 제거 후 최대 2048자의 절대 HTTP(S) URL. 생략 또는 null이면 링크 없음.")
    val hyperlink: String? = null,
)
data class AfterpartyUpdateRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, description = "trim 후 코드포인트 1~50자, 한 줄") val title: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 1, description = "trim 후 코드포인트 1~2000자") val content: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, type = "string", format = "date-time", description = "offset 포함 ISO8601, 미래 시각") val startsAt: OffsetDateTime,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, type = "string", format = "date-time", description = "미래 시각, startsAt보다 이전") val deadline: OffsetDateTime,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, format = "uri",
        description = "앞뒤 공백 제거 후 최대 2048자의 절대 HTTP(S) URL. 생략하면 유지, null이면 삭제.")
    val hyperlink: String? = null,
)
enum class AfterpartyVote { ATTENDING, NOT_ATTENDING }
data class AfterpartyVoteRequest(@field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val response: AfterpartyVote)
data class AdminAfterpartyResponseRequest(@field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val response: AfterpartyResponse)
data class AfterpartyRecipientCountResponse(val generationId: Long, val invitationRoles: Set<AfterpartyInvitationRole>, val recipientCount: Int)
data class AfterpartyCountsResponse(val totalCount: Int, val respondedCount: Int, val attendingCount: Int, val notAttendingCount: Int, val unansweredCount: Int)
data class AdminAfterpartyResponse(
    val afterpartyId: Long, val generationId: Long, val generationNumber: Int, val title: String, val content: String,
    val startsAt: Instant, val startsAtDisplay: String, val deadline: Instant, val deadlineDisplay: String,
    val invitationRoles: Set<AfterpartyInvitationRole>, val state: AfterpartyState, val counts: AfterpartyCountsResponse,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, format = "uri", maxLength = 2048)
    val hyperlink: String?,
)
data class AdminAfterpartyPageResponse(val items: List<AdminAfterpartyResponse>, @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val nextCursor: String?)
data class AfterpartyGroupResponse(
    val groupId: String, val kind: AfterpartyGroupKind,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val teamId: Long?,
    val name: String, val counts: AfterpartyCountsResponse,
)
data class AfterpartyGroupsResponse(val afterpartyId: Long, val groups: List<AfterpartyGroupResponse>)
data class AfterpartyRecipientResponse(
    val recipientId: Long, val userId: Long, val membershipId: Long, val name: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val teamId: Long?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val teamName: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val position: Position?,
    val response: AfterpartyResponse,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val respondedAt: Instant?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val respondedAtDisplay: String?,
)
data class AfterpartyRecipientsResponse(val afterpartyId: Long, val totalCount: Int, val items: List<AfterpartyRecipientResponse>, @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val nextCursor: String?)
data class AfterpartyResponseResult(val afterpartyId: Long, val recipientId: Long, val response: AfterpartyResponse,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val respondedAt: Instant?)
data class AppAfterpartyListItemResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val afterpartyId: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val title: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val startsAt: Instant,
    val startsAtDisplay: String,
    val deadline: Instant, val deadlineDisplay: String, val respondedCount: Int, val state: AfterpartyState,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
        description = "로그인한 회원의 현재 참석 응답. 정산용 목록에서 참석 조사 대상이 아니면 null.")
    val response: AfterpartyResponse?,
) {
    @get:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "투표 마감 시각부터 true. 초대 등 사용자 권한은 별도 적용.")
    val settlementOpen: Boolean get() = state != AfterpartyState.OPEN
}
data class AppAfterpartyPageResponse(val items: List<AppAfterpartyListItemResponse>, @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val nextCursor: String?)
data class AppAfterpartyDetailResponse(
    val afterpartyId: Long, val title: String, val content: String,
    val startsAt: Instant, val startsAtDisplay: String, val deadline: Instant, val deadlineDisplay: String,
    val state: AfterpartyState, val response: AfterpartyResponse,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "미응답이면 null, 참석/불참 응답 후 참석 수 공개") val attendingCount: Int?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, format = "uri", maxLength = 2048)
    val hyperlink: String?,
) {
    @get:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "투표 마감 시각부터 true. 초대 등 사용자 권한은 별도 적용.")
    val settlementOpen: Boolean get() = state != AfterpartyState.OPEN
}
data class AfterpartyAttendeeResponse(
    val recipientId: Long, val userId: Long, val membershipId: Long, val name: String,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val teamId: Long?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val teamName: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val position: Position?,
    @get:com.fasterxml.jackson.annotation.JsonProperty("isMe")
    @get:Schema(name = "isMe", requiredMode = Schema.RequiredMode.REQUIRED) val isMe: Boolean,
)
data class AfterpartyAttendeesResponse(val afterpartyId: Long, val attendingCount: Int, val items: List<AfterpartyAttendeeResponse>, @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true) val nextCursor: String?)

internal fun AfterpartySummary.adminResponse() = AdminAfterpartyResponse(afterpartyId, generationId, generationNumber,
    definition.title, definition.content, definition.startsAt, display(definition.startsAt), definition.deadline, display(definition.deadline),
    definition.invitationRoles, state, counts.response(), definition.hyperlink)
internal fun AfterpartyCounts.response() = AfterpartyCountsResponse(totalCount, respondedCount, attendingCount, notAttendingCount, unansweredCount)
internal fun AfterpartyRecipient.response() = AfterpartyRecipientResponse(recipientId, userId, membershipId, name, teamId, teamName, position,
    response, respondedAt, respondedAt?.let { RESPONSE_TIME.format(it) })
internal fun AfterpartySavedResponse.response(id: Long) = AfterpartyResponseResult(id, recipientId, response, respondedAt)
internal fun display(value: Instant): String = DATE_TIME.format(value)
private val DATE_TIME = DateTimeFormatter.ofPattern("MM.dd '['E']' HH:mm", Locale.KOREAN).withZone(ZoneId.of("Asia/Seoul"))
private val RESPONSE_TIME = DateTimeFormatter.ofPattern("MM.dd HH:mm", Locale.KOREAN).withZone(ZoneId.of("Asia/Seoul"))

internal fun JsonNode.string(name: String): String = get(name)?.takeIf { it.isString }?.stringValue()
    ?: throw IllegalArgumentException("A string field is required.")
internal fun JsonNode.definition(): AfterpartyDefinition {
    require(isObject)
    val roles = get("invitationRoles")?.takeIf { it.isArray && !it.isEmpty }
        ?: throw IllegalArgumentException("invitationRoles is required.")
    val values = (0 until roles.size()).map { index -> val role = roles[index]; require(role.isString); AfterpartyInvitationRole.valueOf(role.stringValue()) }
    require(values.size == values.toSet().size) { "Duplicate roles are not allowed." }
    return AfterpartyDefinition(string("title").trim(), string("content").trim(),
        timestamp(string("startsAt")), timestamp(string("deadline")), values.toSet(), get("hyperlink")?.hyperlinkValue())
}

internal fun JsonNode.update(afterpartyId: Long): UpdateAfterpartyCommand {
    require(isObject)
    return UpdateAfterpartyCommand(afterpartyId, string("title").trim(), string("content").trim(),
        timestamp(string("startsAt")), timestamp(string("deadline")),
        get("hyperlink")?.let { AfterpartyHyperlinkChange(it.hyperlinkValue()) })
}

private fun JsonNode.hyperlinkValue(): String? {
    if (isNull) return null
    require(isString) { "Hyperlink must be a string or null." }
    return stringValue().trim()
}

/** Stateless, versioned cursor bound to endpoint, actor and filters. It is not an authorization grant. */
internal object AfterpartyCursor {
    fun list(anchor: AfterpartyListAnchor?, scope: String): String? = anchor?.let { encode(scope, it.startsAt, it.id) }
    fun recipient(anchor: AfterpartyRecipientAnchor?, scope: String): String? = anchor?.let { encode(scope, it.respondedAt, it.id) }
    fun list(raw: String?, scope: String): AfterpartyListAnchor? = raw?.let {
        val (time, id) = decode(it, scope); AfterpartyListAnchor(requireNotNull(time), id)
    }
    fun recipient(raw: String?, scope: String): AfterpartyRecipientAnchor? = raw?.let {
        val (time, id) = decode(it, scope); AfterpartyRecipientAnchor(time, id)
    }
    private fun encode(scope: String, time: Instant?, id: Long): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString("1|${fingerprint(scope)}|${time ?: "null"}|$id".toByteArray(StandardCharsets.UTF_8))
    private fun decode(raw: String, scope: String): Pair<Instant?, Long> {
        require(raw.length in 1..512)
        val parts = String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split('|')
        require(parts.size == 4 && parts[0] == "1" && parts[1] == fingerprint(scope))
        val id = parts[3].toLong(); require(id > 0)
        return (parts[2].takeUnless { it == "null" }?.let { value -> Instant.parse(value).also(::validInstant) }) to id
    }
    private fun fingerprint(scope: String) = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

private fun timestamp(raw: String): Instant {
    val date = OffsetDateTime.parse(raw)
    require(date.year in 1..9999) { "Timestamp year must be between 1 and 9999." }
    return date.toInstant().truncatedTo(ChronoUnit.MICROS).also(::validInstant)
}
private fun validInstant(value: Instant) {
    require(value.atOffset(ZoneOffset.UTC).year in 1..9999 && value.nano % 1000 == 0) { "Timestamp is outside the supported range." }
}
