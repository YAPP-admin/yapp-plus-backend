package backend.yappplus.notification.persistence

import org.springframework.jdbc.core.JdbcTemplate

/** Two-int advisory namespace is separate from the existing single-bigint identity locks.
 * Business actors take shared before User locks. Push DB transactions take exclusive before
 * job/delivery/device locks, including implicit FK actions. Never hold this gate over external I/O.
 */
internal object NotificationMutationGate {
    fun actor(jdbc:JdbcTemplate) { jdbc.queryForList("SELECT pg_advisory_xact_lock_shared(17380,147)") }
    fun worker(jdbc:JdbcTemplate) {
        val actorHeld=jdbc.queryForObject("""SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND pid=pg_backend_pid()
            AND classid=17380 AND objid=147 AND objsubid=2 AND mode='ShareLock' AND granted""",Int::class.java)!!
        check(actorHeld==0) { "Notification actor gate cannot be upgraded to a worker gate." }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(17380,147)")
    }
}
