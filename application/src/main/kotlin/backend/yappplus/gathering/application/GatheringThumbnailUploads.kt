package backend.yappplus.gathering.application

import java.time.Clock

class GatheringThumbnailUploads(private val photos: GatheringPhotoUploadPort, private val clock: Clock) {
    fun presign(filename: String, spec: GatheringPhotoUploadSpec): GatheringPhotoUpload {
        if (filename.isBlank() || filename.length > 255 || '\u0000' in filename) {
            throw InvalidGatheringPostWriteException()
        }
        val reservation = newGatheringPhotoReservation(spec, clock.instant(), "gathering/thumbnails")
        return photos.signUpload(reservation, GATHERING_UPLOAD_TTL)
    }
}
