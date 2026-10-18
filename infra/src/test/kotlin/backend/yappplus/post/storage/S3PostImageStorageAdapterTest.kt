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
import software.amazon.awssdk.services.s3.presigner.S3Presigner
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
})

private fun checksumSha256(): String = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
