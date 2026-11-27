package backend.yappplus.post.storage

import backend.yappplus.post.application.PostImageStorageException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteMarkerEntry
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse
import software.amazon.awssdk.services.s3.model.ObjectVersion
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.Base64

class S3PostImageStorageAdapterTest : FunSpec({
    val region = Region.AP_NORTHEAST_2
    val credentials = StaticCredentialsProvider.create(
        AwsBasicCredentials.create("test-access-key", "test-secret-key"),
    )
    val client = S3Client.builder()
        .region(region)
        .credentialsProvider(credentials)
        .httpClientBuilder(UrlConnectionHttpClient.builder())
        .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
        .build()
    val presigner = S3Presigner.builder()
        .region(region)
        .credentialsProvider(credentials)
        .build()

    afterSpec {
        presigner.close()
        client.close()
    }

    test("버킷이 비어 있으면 이미지 업로드 URL을 발급하지 않는다") {
        val adapter = S3PostImageStorageAdapter(client, presigner, "")

        shouldThrow<PostImageStorageException> {
            adapter.presignPut(
                imageKey = "posts/1/image.png",
                contentType = "image/png",
                checksumSha256 = checksumSha256(),
                ttl = Duration.ofMinutes(15),
            )
        }
    }

    test("업로드 URL은 체크섬과 중복 방지 헤더를 서명 계약으로 제공한다") {
        val adapter = S3PostImageStorageAdapter(client, presigner, "yappplus-test-images")
        val checksum = checksumSha256()

        val upload = adapter.presignPut(
            imageKey = "posts/1/image.png",
            contentType = "image/png",
            checksumSha256 = checksum,
            ttl = Duration.ofMinutes(15),
        )

        upload.imageKey shouldBe "posts/1/image.png"
        upload.uploadUrl shouldContain "yappplus-test-images"
        upload.requiredHeaders shouldBe mapOf(
            "Content-Type" to "image/png",
            "x-amz-checksum-sha256" to checksum,
            "If-None-Match" to "*",
        )
    }

    test("다운로드 URL은 설정된 비공개 버킷 객체를 가리킨다") {
        val adapter = S3PostImageStorageAdapter(client, presigner, "yappplus-test-images")

        val download = adapter.presignGet("posts/1/image.png", Duration.ofMinutes(5))

        download.url shouldContain "yappplus-test-images"
        download.url shouldContain "posts/1/image.png"
    }

    test("공지 이미지 삭제는 마커를 먼저 만들고 모든 버전을 지운 뒤 늦은 재업로드도 재검사한다") {
        val key = "posts/1/image.png"
        val versions = mutableListOf("v1", "v2")
        val markers = mutableListOf<String>()
        val events = mutableListOf<String>()
        val fake = Proxy.newProxyInstance(S3Client::class.java.classLoader, arrayOf(S3Client::class.java)) { _, method, args ->
            when (method.name) {
                "deleteObject" -> {
                    val request = args!![0] as DeleteObjectRequest
                    check(request.key() == key)
                    val versionId = request.versionId()
                    if (versionId == null) {
                        markers += "m${markers.size + 1}"
                        events += "marker"
                    } else {
                        versions.remove(versionId)
                        markers.remove(versionId)
                        events += "delete:$versionId"
                    }
                    DeleteObjectResponse.builder().build()
                }
                "listObjectVersions" -> {
                    val request = args!![0] as ListObjectVersionsRequest
                    check(request.prefix() == key)
                    val firstPage = request.keyMarker() == null && versions.size > 1
                    ListObjectVersionsResponse.builder()
                        .versions((if (firstPage) versions.take(1) else if (request.keyMarker() != null) versions.drop(1) else versions)
                            .map { ObjectVersion.builder().key(key).versionId(it).build() })
                        .deleteMarkers((if (firstPage) emptyList() else markers)
                            .map { DeleteMarkerEntry.builder().key(key).versionId(it).build() })
                        .isTruncated(firstPage)
                        .nextKeyMarker(if (firstPage) key else null)
                        .nextVersionIdMarker(if (firstPage) versions.first() else null)
                        .build()
                }
                else -> error("예상하지 못한 S3 호출: ${method.name}")
            }
        } as S3Client
        val adapter = S3PostImageStorageAdapter(fake, presigner, "yappplus-test-images")

        adapter.purgeVersions(key, removeMarkers = false)
        events.first() shouldBe "marker"
        versions shouldBe emptyList()
        markers.isNotEmpty() shouldBe true

        versions += "late-upload"
        adapter.purgeVersions(key, removeMarkers = true)
        versions shouldBe emptyList()
        markers shouldBe emptyList()
        ("delete:late-upload" in events) shouldBe true
    }
})

private fun checksumSha256(): String = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
