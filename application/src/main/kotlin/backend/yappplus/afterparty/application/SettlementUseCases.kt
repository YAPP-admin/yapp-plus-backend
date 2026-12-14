package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.*
import backend.yappplus.user.Position
import java.time.Instant

data class SettlementInput(val bank: SettlementBank, val account: SettlementAccount, val amounts: SettlementAmounts,
    val recipientIds: Set<Long>, val imageIds: List<Long>, val recipientUserIds: Set<Long>? = null) {
    init {
        require(recipientUserIds == null || recipientIds.isEmpty())
        require((recipientUserIds ?: recipientIds).all { it > 0 } && imageIds.all { it > 0 })
        require(imageIds.size <= 5 && imageIds.distinct().size == imageIds.size)
        amounts.receivable((recipientUserIds ?: recipientIds).size)
    }
}
data class SettlementAnchor(val createdAt: Instant, val id: Long)
data class SettlementPerson(val recipientId: Long?, val userId: Long, val membershipId: Long, val name: String,
    val teamId: Long?, val teamName: String?, val position: Position?, val paymentStatus: SettlementPaymentStatus? = null,
    val statusChangedAt: Instant? = null, val generationIds: List<Long> = emptyList())
data class SettlementPhoto(val imageId: Long, val key: String, val versionId: String, val registeredAt: Instant?, val expiresAt: Instant?, val removed: Boolean = false)
data class SettlementRecord(
    val settlementId: Long, val afterpartyId: Long, val creatorId: Long, val creatorName: String, val isMe: Boolean,
    val amounts: SettlementAmounts, val bank: SettlementBank, val encryptedAccount: ByteArray,
    val debtorCount: Int, val paidCount: Int, val paymentStatus: SettlementPaymentStatus?,
    val createdAt: Instant, val revision: Long, val recipientIds: Set<Long>, val photos: List<SettlementPhoto>,
    val statusChangedAt: Instant? = null,
    val recipientUserIds: Set<Long> = emptySet(),
)
data class SettlementView(val record: SettlementRecord, val account: SettlementAccount)
data class SettlementListPage(val items: List<SettlementRecord>, val nextAnchor: SettlementAnchor?)
data class SettlementPeoplePage(val items: List<SettlementPerson>, val nextId: Long?)
data class SettlementCreateCommand(val afterpartyId: Long, val userId: Long, val input: SettlementInput,
    val encryptedAccount: ByteArray, val inspected: List<SettlementInspectedPhoto>)
data class SettlementUpdateCommand(val afterpartyId: Long, val settlementId: Long, val userId: Long, val expectedRevision: Long,
    val input: SettlementInput, val encryptedAccount: ByteArray, val accountChanged: Boolean, val inspected: List<SettlementInspectedPhoto>)
data class SettlementPaymentResult(val settlementId: Long, val recipientId: Long, val paymentStatus: SettlementPaymentStatus, val statusChangedAt: Instant)

interface SettlementPort {
    fun participants(afterpartyId: Long, userId: Long, afterId: Long?, limit: Int?, settlementId: Long? = null): SettlementPeoplePage
    fun create(command: SettlementCreateCommand): SettlementRecord
    fun list(afterpartyId: Long, userId: Long, anchor: SettlementAnchor?, limit: Int?): SettlementListPage
    fun detail(afterpartyId: Long, settlementId: Long, userId: Long, ownerOnly: Boolean = false): SettlementRecord
    fun update(command: SettlementUpdateCommand): SettlementRecord
    fun payment(afterpartyId: Long, settlementId: Long, userId: Long, status: SettlementPaymentStatus): SettlementPaymentResult
    fun recipients(afterpartyId: Long, settlementId: Long, userId: Long, status: SettlementPaymentStatus, afterId: Long?, limit: Int): SettlementPeoplePage
}
class SettlementService(private val port: SettlementPort, private val cipher: SettlementAccountCipherPort,
    private val photos: SettlementPhotoService) {
    fun participants(afterpartyId: Long, userId: Long, afterId: Long?, settlementId: Long? = null) = ids(afterpartyId, userId).let { port.participants(afterpartyId, userId, afterId, afterId?.let { 20 }, settlementId) }
    fun create(afterpartyId: Long, userId: Long, input: SettlementInput): SettlementView {
        ids(afterpartyId, userId)
        port.participants(afterpartyId, userId, null, 1) // Reject unauthorized creation before any S3/KMS call.
        val inspected = photos.inspect(afterpartyId, userId, null, input.imageIds)
        val encrypted = cipher.encrypt(input.account, SettlementAccountScope(userId, afterpartyId))
        return SettlementView(port.create(SettlementCreateCommand(afterpartyId, userId, input, encrypted, inspected)), input.account)
    }
    fun list(afterpartyId: Long, userId: Long, anchor: SettlementAnchor?, all: Boolean = false): SettlementListPage {
        ids(afterpartyId, userId)
        require(!all || anchor == null)
        return port.list(afterpartyId, userId, anchor, if (all) null else 20)
    }
    fun account(record: SettlementRecord): SettlementAccount = cipher.decrypt(record.encryptedAccount, SettlementAccountScope(record.creatorId, record.afterpartyId))
    fun detail(afterpartyId: Long, settlementId: Long, userId: Long, ownerOnly: Boolean = false): SettlementView {
        ids(afterpartyId, settlementId, userId)
        val record = port.detail(afterpartyId, settlementId, userId, ownerOnly)
        return SettlementView(record, cipher.decrypt(record.encryptedAccount, SettlementAccountScope(record.creatorId, record.afterpartyId)))
    }
    fun update(afterpartyId: Long, settlementId: Long, userId: Long, expectedRevision: Long, input: SettlementInput): SettlementView {
        ids(afterpartyId, settlementId, userId); require(expectedRevision >= 0)
        val current = detail(afterpartyId, settlementId, userId, true)
        if (current.record.revision != expectedRevision) throw SettlementRevisionConflictException()
        val changed = current.account != input.account
        val encrypted = if (changed) cipher.encrypt(input.account, SettlementAccountScope(userId, afterpartyId)) else current.record.encryptedAccount
        val inspected = photos.inspect(afterpartyId, userId, settlementId, input.imageIds)
        return SettlementView(port.update(SettlementUpdateCommand(afterpartyId, settlementId, userId, expectedRevision, input, encrypted, changed, inspected)), input.account)
    }
    fun payment(afterpartyId: Long, settlementId: Long, userId: Long, status: SettlementPaymentStatus) =
        ids(afterpartyId, settlementId, userId).let { port.payment(afterpartyId, settlementId, userId, status) }
    fun recipients(afterpartyId: Long, settlementId: Long, userId: Long, status: SettlementPaymentStatus, afterId: Long?) =
        ids(afterpartyId, settlementId, userId).let { port.recipients(afterpartyId, settlementId, userId, status, afterId, 20) }
    private fun ids(vararg values: Long) { require(values.all { it > 0 }) }
}
