package backend.yappplus.afterparty.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class SettlementPhotoReservation(val imageId: Long, val key: String, val ownerUserId: Long, val afterpartyId: Long,
    val contentType: String, val sizeBytes: Long, val checksum: String, val reservedUntil: Instant,
    val settlementId: Long?, val versionId: String?, val expiresAt: Instant?, val removed: Boolean)
data class SettlementImageMetadata(val contentType: String, val sizeBytes: Long, val checksum: String, val versionId: String)
data class SettlementInspectedPhoto(val imageId: Long, val versionId: String)
data class SettlementPhotoUpload(val imageId: Long, val uploadUrl: String, val signedHeaders: Map<String,String>, val expiresAt: Instant)
data class SettlementPhotoRead(val imageId: Long, val readUrl: String?, val expiresAt: Instant?, val retentionExpiresAt: Instant?)
data class SettlementPhotoDeletion(val imageId: Long, val key: String, val lease: UUID, val sweepStartedAt: Instant)
interface SettlementPhotoPort {
    fun reserve(afterpartyId: Long, userId: Long, settlementId: Long?, key: String, contentType: String, bytes: Long, checksum: String, until: Instant): Long
    fun reservations(afterpartyId: Long, userId: Long, settlementId: Long?, ids: List<Long>): List<SettlementPhotoReservation>
    fun claimCleanup(now: Instant, limit: Int): List<SettlementPhotoDeletion>
    fun finishCleanup(candidate: SettlementPhotoDeletion, now: Instant, success: Boolean)
}
interface SettlementImageStoragePort {
    fun presignPut(key: String, contentType: String, checksum: String, ttl: Duration): Pair<String,Map<String,String>>
    fun inspect(key: String): SettlementImageMetadata
    fun prefix(key: String, versionId: String): ByteArray
    fun presignGet(key: String, versionId: String, ttl: Duration): String
    fun deleteVersions(key: String)
}
class SettlementPhotoService(private val port: SettlementPhotoPort, private val storage: SettlementImageStoragePort, private val clock: Clock) {
    fun presign(afterpartyId: Long, userId: Long, settlementId: Long?, filename: String, contentType: String, bytes: Long, checksum: String): SettlementPhotoUpload {
        require(afterpartyId > 0 && userId > 0 && (settlementId == null || settlementId > 0))
        require(filename.isNotBlank() && filename.length <= 255)
        require(contentType in setOf("image/jpeg","image/png") && bytes in 1..10_485_760)
        require(runCatching { Base64.getDecoder().decode(checksum).size }.getOrNull() == 32)
        val key = "afterparty/settlements/${UUID.randomUUID()}"
        val until = clock.instant().plusSeconds(300)
        val id = port.reserve(afterpartyId, userId, settlementId, key, contentType, bytes, checksum, until)
        val signedAt = clock.instant()
        val seconds = Duration.between(signedAt,until).seconds
        require(seconds>0) { "Upload reservation expired before signing." }
        val ttl = Duration.ofSeconds(minOf(300L,seconds))
        val signed = storage.presignPut(key, contentType, checksum, ttl)
        return SettlementPhotoUpload(id, signed.first, signed.second, signedAt.plus(ttl))
    }
    fun inspect(afterpartyId: Long, userId: Long, settlementId: Long?, ids: List<Long>): List<SettlementInspectedPhoto> {
        require(ids.size <= 5 && ids.distinct().size == ids.size && ids.all { it > 0 })
        if (ids.isEmpty()) return emptyList()
        return port.reservations(afterpartyId,userId,settlementId,ids).map { expected ->
            if (expected.versionId != null && expected.settlementId == settlementId && !expected.removed)
                return@map SettlementInspectedPhoto(expected.imageId, expected.versionId)
            require(expected.reservedUntil > clock.instant()) { "Upload reservation expired." }
            val actual = storage.inspect(expected.key)
            require(actual.contentType == expected.contentType && actual.sizeBytes == expected.sizeBytes && actual.checksum == expected.checksum)
            val prefix = storage.prefix(expected.key, actual.versionId)
            val magic = if (actual.contentType == "image/jpeg") prefix.size >= 3 && prefix[0] == 0xff.toByte() && prefix[1] == 0xd8.toByte() && prefix[2] == 0xff.toByte()
                else prefix.take(8) == listOf(0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a).map(Int::toByte)
            require(magic) { "Invalid image content." }
            SettlementInspectedPhoto(expected.imageId, actual.versionId)
        }
    }
    fun read(photo: SettlementPhoto): SettlementPhotoRead {
        val now = clock.instant()
        val seconds = photo.expiresAt?.let { Duration.between(now,it).seconds } ?: 0L
        val ttl = minOf(seconds,300L)
        val url = if (!photo.removed && ttl>0) storage.presignGet(photo.key,photo.versionId,Duration.ofSeconds(ttl)) else null
        return SettlementPhotoRead(photo.imageId,url,if(url!=null)now.plusSeconds(ttl)else null,photo.expiresAt)
    }
    fun cleanup(limit: Int = 100): Int {
        val now = clock.instant()
        val candidates = port.claimCleanup(now,limit)
        candidates.forEach { item ->
            val sweep = item.copy(sweepStartedAt=clock.instant())
            val success = runCatching { storage.deleteVersions(sweep.key) }.isSuccess
            port.finishCleanup(sweep,clock.instant(),success)
        }
        return candidates.size
    }
}
