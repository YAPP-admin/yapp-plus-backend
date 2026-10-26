package backend.yappplus.attendance.storage

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteMarkerEntry
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse
import software.amazon.awssdk.services.s3.model.ObjectVersion
import software.amazon.awssdk.services.s3.paginators.ListObjectVersionsIterable
import software.amazon.awssdk.services.s3.presigner.S3Presigner

internal class S3TeamAttendancePhotoAdapterTest : FunSpec({
    test("만료된 사진의 모든 정확한 키 버전과 삭제 표시만 영구 삭제한다") {
        val key = "attendance/team/photo-1"
        val s3 = mock(S3Client::class.java)
        val presigner = mock(S3Presigner::class.java)
        val pages = mock(ListObjectVersionsIterable::class.java)
        val response = ListObjectVersionsResponse.builder()
            .versions(
                ObjectVersion.builder().key(key).versionId("v1").build(),
                ObjectVersion.builder().key("$key-copy").versionId("other").build(),
            )
            .deleteMarkers(DeleteMarkerEntry.builder().key(key).versionId("marker").build())
            .build()
        `when`(s3.listObjectVersionsPaginator(any(ListObjectVersionsRequest::class.java))).thenReturn(pages)
        `when`(pages.iterator()).thenReturn(mutableListOf(response).iterator())
        S3TeamAttendancePhotoAdapter(s3, presigner, "private-bucket").deleteAllVersions(key)
        val deleted = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)
        verify(s3, times(2)).deleteObject(deleted.capture())
        deleted.allValues.map { it.key() to it.versionId() } shouldBe listOf(key to "v1", key to "marker")
    }
})
