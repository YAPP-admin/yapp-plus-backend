package backend.yappplus.attendance.application

import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

internal class UserTeamPhotoQueryServiceTest : FunSpec({
    val now = Instant.parse("2026-11-23T02:00:00Z")
    fun photo(uploaded: Instant = now.minusSeconds(60), deleted: Boolean = false,
              status: UserTeamPhotoStatus = UserTeamPhotoStatus.PENDING, reason: String? = null) = UserTeamPhotoRecord(
        1, 2, "팀", status, uploaded, now, 3, "제출자", 4, "private-key", "version-1", deleted, reason,
    )
    test("미제출은 사진과 URL 발급 없이 null을 반환한다") {
        val storage = QueryPhotoStorage()
        UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> null }, storage, Clock.fixed(now, ZoneOffset.UTC))
            .find(1, UserId(2)) shouldBe null
        storage.calls shouldBe 0
    }
    test("권한이 확인된 사진의 버전을 고정해 최대 5분 URL을 발급한다") {
        val storage = QueryPhotoStorage()
        val result = UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> photo() }, storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))!!
        storage.ttl shouldBe Duration.ofMinutes(5)
        storage.version shouldBe "version-1"
        result.imageUrlExpiresAt shouldBe now.plusSeconds(300)
    }
    test("반려 사유는 사진 조회 서비스에서 변경하지 않고 전달한다") {
        val storage = QueryPhotoStorage()
        val result = UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> photo(status = UserTeamPhotoStatus.REJECTED, reason = "얼굴 확인 불가") },
            storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))!!
        result.record.rejectionReason shouldBe "얼굴 확인 불가"
    }
    test("6개월 만료까지 1분이면 URL도 1분까지만 허용한다") {
        val storage = QueryPhotoStorage()
        val uploaded = Instant.parse("2026-05-23T02:01:00Z")
        val result = UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> photo(uploaded) }, storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))!!
        storage.ttl shouldBe Duration.ofMinutes(1)
        result.imageUrlExpiresAt shouldBe now.plusSeconds(60)
    }
    test("정확히 6개월이 되거나 객체가 삭제되면 메타데이터만 반환한다") {
        listOf(photo(Instant.parse("2026-05-23T02:00:00Z")), photo(deleted = true)).forEach { record ->
            val storage = QueryPhotoStorage()
            val result = UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> record }, storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))!!
            result.record shouldBe record
            result.imageUrl shouldBe null
            result.imageUrlExpiresAt shouldBe null
            storage.calls shouldBe 0
        }
    }
    test("권한 없는 요청은 URL을 발급하지 않는다") {
        val storage = QueryPhotoStorage()
        shouldThrow<TeamPhotoNotEligibleException> {
            UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> throw TeamPhotoNotEligibleException() }, storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))
        }
        storage.calls shouldBe 0
    }
    test("외부 저장소 발급 실패는 성공 응답으로 숨기지 않는다") {
        val storage = QueryPhotoStorage().apply { fail = true }
        shouldThrow<TeamPhotoStorageException> {
            UserTeamPhotoQueryService(UserTeamPhotoQueryPort { _, _ -> photo() }, storage, Clock.fixed(now, ZoneOffset.UTC)).find(1, UserId(2))
        }
    }
})

private class QueryPhotoStorage : TeamPhotoStoragePort {
    var calls = 0
    var ttl: Duration? = null
    var version: String? = null
    var fail = false
    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String {
        if (fail) throw TeamPhotoStorageException()
        calls++; this.ttl = ttl; version = versionId
        return "https://image.example.test/photo"
    }
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl = error("사용하지 않음")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("사용하지 않음")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("사용하지 않음")
    override fun deleteAllVersions(imageKey: String) = error("사용하지 않음")
}
