package backend.yappplus.impromptu

class InvalidImpromptuRecordException : RuntimeException("Invalid impromptu record.")

class ImpromptuRecordDraft(body: String?, photoReferences: List<String?>) {
    val body: String? = body?.takeUnless(String::isBlank)
    val photoReferences: List<String>

    init {
        if (body != null && (body.codePointCount(0, body.length) > 500 || '\u0000' in body)) {
            throw InvalidImpromptuRecordException()
        }
        if (photoReferences.size !in 1..10 || photoReferences.distinct().size != photoReferences.size) {
            throw InvalidImpromptuRecordException()
        }
        this.photoReferences = photoReferences.map {
            it?.takeIf { reference -> reference.isNotBlank() && '\u0000' !in reference }
                ?: throw InvalidImpromptuRecordException()
        }
    }
}
