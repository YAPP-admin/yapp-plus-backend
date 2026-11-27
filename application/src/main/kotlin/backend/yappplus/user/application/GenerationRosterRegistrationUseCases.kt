package backend.yappplus.user.application

import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.PhoneNumber
import backend.yappplus.user.Position

data class RegisterGenerationRosterCommand(
    val pathGenerationId: Long,
    val generationId: Long?,
    val entries: List<GenerationRosterInput>?,
    val actorStaffId: Long,
)

data class GenerationRosterInput(
    val clientRowId: String?,
    val generationId: Long?,
    val name: String?,
    val phoneNumber: String?,
    val position: String?,
    val role: String?,
)

data class GenerationRosterFieldError(
    val rowIndex: Int?,
    val clientRowId: String?,
    val field: String,
    val errorCode: String,
)

class InvalidGenerationRosterException(val errors: List<GenerationRosterFieldError>) : RuntimeException("Invalid generation roster registration")
class GenerationRosterNotFoundException : RuntimeException("Generation not found")
class GenerationRosterConflictException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class GenerationRosterPersistenceException(cause: Throwable) : RuntimeException("Generation roster registration failed", cause)

data class ValidatedGenerationRosterRow(
    val clientRowId: String,
    val name: String,
    val phoneNumber: PhoneNumber,
    val position: Position,
    val role: GenerationRosterRole,
)

data class GenerationRosterBatch(
    val generationId: GenerationId,
    val actorStaffId: StaffId,
    val rows: List<ValidatedGenerationRosterRow>,
)

enum class GenerationRosterAction { CREATED, UPDATED, UNCHANGED }

data class GenerationRosterRowResult(
    val clientRowId: String,
    val rosterEntryId: Long,
    val action: GenerationRosterAction,
)

data class GenerationRosterRegistrationResult(
    val registrationId: Long,
    val generationId: Long,
    val rows: List<GenerationRosterRowResult>,
) {
    val createdCount: Int get() = rows.count { it.action == GenerationRosterAction.CREATED }
    val updatedCount: Int get() = rows.count { it.action == GenerationRosterAction.UPDATED }
    val unchangedCount: Int get() = rows.count { it.action == GenerationRosterAction.UNCHANGED }
}

fun interface RegisterGenerationRosterUseCase {
    fun register(command: RegisterGenerationRosterCommand): GenerationRosterRegistrationResult
}

/** The adapter must persist the batch and every row audit in one transaction. */
fun interface GenerationRosterRegistrationPort {
    fun register(batch: GenerationRosterBatch): GenerationRosterRegistrationResult
}

class GenerationRosterRegistrationService(
    private val port: GenerationRosterRegistrationPort,
) : RegisterGenerationRosterUseCase {
    override fun register(command: RegisterGenerationRosterCommand): GenerationRosterRegistrationResult {
        val errors = mutableListOf<GenerationRosterFieldError>()
        fun error(index: Int?, rowId: String?, field: String, code: String) {
            errors += GenerationRosterFieldError(index, rowId, field, code)
        }

        if (command.pathGenerationId <= 0) error(null, null, "generationId", "INVALID_VALUE")
        if (command.generationId != command.pathGenerationId) error(null, null, "generationId", "GENERATION_MISMATCH")
        if (command.actorStaffId <= 0) error(null, null, "actorStaffId", "INVALID_VALUE")
        val inputs = command.entries
        if (inputs == null || inputs.size !in 1..MAX_ROWS) error(null, null, "entries", "INVALID_SIZE")

        val seenRowIds = mutableSetOf<String>()
        val seenPhones = mutableSetOf<String>()
        val rows = inputs.orEmpty().mapIndexedNotNull { index, input ->
            val rowId = input.clientRowId?.trim()
            if (rowId.isNullOrEmpty()) error(index, input.clientRowId, "clientRowId", "REQUIRED")
            else if (rowId.length > MAX_ROW_ID_LENGTH) error(index, rowId, "clientRowId", "TOO_LONG")
            else if (!seenRowIds.add(rowId)) error(index, rowId, "clientRowId", "DUPLICATE")

            if (input.generationId != command.pathGenerationId) error(index, rowId, "generationId", "GENERATION_MISMATCH")

            val name = input.name?.trim()
            if (name.isNullOrEmpty()) error(index, rowId, "name", "REQUIRED")
            else if (name.length > MAX_NAME_LENGTH) error(index, rowId, "name", "TOO_LONG")

            val phone = input.phoneNumber
            if (phone == null) error(index, rowId, "phoneNumber", "REQUIRED")
            else if (!PHONE_PATTERN.matches(phone)) error(index, rowId, "phoneNumber", "INVALID_FORMAT")
            else if (!seenPhones.add(phone)) error(index, rowId, "phoneNumber", "DUPLICATE")

            val position = input.position?.let { value -> Position.entries.firstOrNull { it.name == value } }
            if (position == null) error(index, rowId, "position", if (input.position.isNullOrBlank()) "REQUIRED" else "INVALID_VALUE")
            val role = input.role?.let { value -> GenerationRosterRole.entries.firstOrNull { it.name == value } }
            if (role == null) error(index, rowId, "role", if (input.role.isNullOrBlank()) "REQUIRED" else "INVALID_VALUE")

            if (rowId.isNullOrEmpty() || rowId.length > MAX_ROW_ID_LENGTH || name.isNullOrEmpty() ||
                name.length > MAX_NAME_LENGTH || phone == null || !PHONE_PATTERN.matches(phone) ||
                position == null || role == null
            ) null
            else ValidatedGenerationRosterRow(
                clientRowId = rowId,
                name = name,
                phoneNumber = PhoneNumber("+82${phone.substring(1).replace("-", "")}"),
                position = position,
                role = role,
            )
        }
        if (errors.isNotEmpty()) throw InvalidGenerationRosterException(errors)
        return port.register(GenerationRosterBatch(GenerationId(command.pathGenerationId), StaffId(command.actorStaffId), rows))
    }

    private companion object {
        const val MAX_ROWS = 1000
        const val MAX_ROW_ID_LENGTH = 100
        const val MAX_NAME_LENGTH = 100
        val PHONE_PATTERN = Regex("^010-[0-9]{4}-[0-9]{4}$")
    }
}
