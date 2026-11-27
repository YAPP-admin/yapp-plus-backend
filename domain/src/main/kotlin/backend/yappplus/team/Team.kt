package backend.yappplus.team

@JvmInline
value class TeamId(val value: Long) {
    init {
        require(value > 0) { "Team id must be positive." }
    }
}

class Team(
    val id: TeamId? = null,
    val generationId: Long,
    name: String,
    serviceName: String?,
    val deletedAt: java.time.Instant? = null,
) {
    var name: String = name
        private set
    var serviceName: String? = serviceName
        private set

    init {
        require(generationId > 0) { "Generation id must be positive." }
        require(name.isNotBlank()) { "Team name must not be blank." }
    }

    fun rename(name: String, serviceName: String?) {
        require(name.isNotBlank()) { "Team name must not be blank." }
        check(deletedAt == null) { "Deleted team cannot be modified." }
        this.name = name
        this.serviceName = serviceName
    }
}
