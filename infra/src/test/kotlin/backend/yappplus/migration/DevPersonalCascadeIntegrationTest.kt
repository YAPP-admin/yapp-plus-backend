package backend.yappplus.migration

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.api.FlywayException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

internal class DevPersonalCascadeIntegrationTest : FunSpec({
    val postgres = PostgreSQLContainer("postgres:17-alpine")
    val nextDatabase = AtomicInteger()

    beforeSpec { postgres.start() }
    afterSpec { postgres.stop() }

    fun database(): Pair<String, JdbcTemplate> {
        val name = "cascade_case_${nextDatabase.incrementAndGet()}"
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        val url = "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(5432)}/$name"
        return url to JdbcTemplate(DriverManagerDataSource(url, postgres.username, postgres.password))
    }

    fun defaultFlyway(url: String) = configuredMigrationFlyway(url, postgres.username, postgres.password, false)
    fun devFlyway(url: String) = configuredMigrationFlyway(url, postgres.username, postgres.password, true)

    test("dev 전용 suffix는 기본 실행에서 제외되고 dev MIGRATE와 CHECK에서 한 번만 적용된다") {
        val (url, jdbc) = database()
        val regular = defaultFlyway(url)
        regular.info().all().count { it.script?.endsWith(".devsql") == true } shouldBe 0
        regular.migrate()
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql'", Int::class.java) shouldBe 0
        jdbc.queryForObject("SELECT confdeltype::text FROM pg_constraint WHERE conname='fk_members_user'", String::class.java) shouldBe "a"
        val originalDefinitions = expectedDevPersonalFks.associate { fk ->
            fk.name to jdbc.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=to_regclass(?) AND conname=?",
                String::class.java, "public.${fk.childTable}", fk.name,
            )!!
        }

        val dev = devFlyway(url)
        dev.info().all().count { it.script?.endsWith(".devsql") == true } shouldBe 1
        executeFlywayOperation(dev, FlywayOperation.MIGRATE)
        DriverManager.getConnection(url, postgres.username, postgres.password).use(::verifyDevCascadeActions)
        executeFlywayOperation(dev, FlywayOperation.CHECK)
        executeFlywayOperation(dev, FlywayOperation.MIGRATE)
        executeFlywayOperation(dev, FlywayOperation.CHECK)
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success AND script LIKE '%.devsql'", Int::class.java) shouldBe 1
        shouldThrow<FlywayException> { regular.validate() }

        val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
            VALUES (99101,'개인 검증','2600-01-01','2600-12-31') RETURNING id""", Long::class.java)!!
        val user = user(jdbc, "private")
        val member = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, user)!!
        val membership = membership(jdbc, generation, user, member)
        val session = jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at)
            VALUES (?,'개인 세션','TEAM',clock_timestamp(),clock_timestamp()+interval '1 hour') RETURNING id""", Long::class.java, generation)!!
        val record = jdbc.queryForObject("""INSERT INTO attendance_records(generation_id,session_id,membership_id,presence_status)
            VALUES (?,?,?,'UNDECIDED') RETURNING id""", Long::class.java, generation, session, membership)!!
        jdbc.update("""INSERT INTO attendance_event_log(generation_id,session_id,membership_id,event_type,occurred_at,legacy,attendance_record_id,checked_in_at)
            VALUES (?,?,?,'CODE_CHECK_IN',clock_timestamp(),true,?,clock_timestamp())""", generation, session, membership, record)
        jdbc.update("DELETE FROM users WHERE id=?", user) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM memberships WHERE id=?", Int::class.java, membership) shouldBe 0
        jdbc.queryForObject("SELECT COUNT(*) FROM attendance_records WHERE id=?", Int::class.java, record) shouldBe 0
        jdbc.queryForObject("SELECT COUNT(*) FROM attendance_event_log WHERE membership_id=?", Int::class.java, membership) shouldBe 0
        jdbc.queryForObject("SELECT COUNT(*) FROM sessions WHERE id=?", Int::class.java, session) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM generations WHERE id=?", Int::class.java, generation) shouldBe 1

        jdbc.execute("ALTER TABLE members DROP CONSTRAINT fk_members_user, ADD CONSTRAINT fk_members_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE DEFERRABLE")
        shouldThrow<IllegalStateException> {
            DriverManager.getConnection(url, postgres.username, postgres.password).use(::verifyDevCascadeActions)
        }
        val reverseSql = checkNotNull(
            DevPersonalCascadeIntegrationTest::class.java.classLoader.getResource("dev_personal_cascade_reverse.sql"),
        ).readText()
        jdbc.execute(reverseSql)
        expectedDevPersonalFks.forEach { fk ->
            jdbc.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=to_regclass(?) AND conname=?",
                String::class.java, "public.${fk.childTable}", fk.name,
            ) shouldBe originalDefinitions[fk.name]
        }
    }

    test("운영 마이그레이션은 이미 적용된 개발 이력을 재실행하지 않고 체크섬 불일치를 차단한다") {
        val (url, jdbc) = database()
        fun operatingFlyway() = configuredMigrationFlyway(url, postgres.username, postgres.password, false, operatingHistory = true)

        defaultFlyway(url).migrate()
        shouldThrow<IllegalStateException> { operatingFlyway() }
        devFlyway(url).migrate()
        executeFlywayOperation(operatingFlyway(), FlywayOperation.MIGRATE)
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql'", Int::class.java) shouldBe 1
        jdbc.update("UPDATE flyway_schema_history SET checksum = 0 WHERE script LIKE '%.devsql'")
        shouldThrow<IllegalStateException> { operatingFlyway() }
    }

    test("공유 TEAM 사진과 정산이 참조하는 사용자는 삭제되지 않고 공유 행도 보존된다") {
        val (url, jdbc) = database()
        devFlyway(url).migrate()
        val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
            VALUES (99102,'공유 검증','2600-01-01','2600-12-31') RETURNING id""", Long::class.java)!!
        val user = user(jdbc, "photo")
        val member = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, user)!!
        val membership = membership(jdbc, generation, user, member)
        val team = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,'공유팀') RETURNING id", Long::class.java, generation)!!
        val session = jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at)
            VALUES (?,'공유 세션','TEAM',clock_timestamp(),clock_timestamp()+interval '1 hour') RETURNING id""", Long::class.java, generation)!!
        val upload = jdbc.queryForObject("""INSERT INTO team_attendance_photo_uploads
            (generation_id,session_id,team_id,uploader_membership_id,image_key,content_type,size_bytes,checksum_sha256,expires_at)
            VALUES (?,?,?,?,'dev-review-photo','image/jpeg',1,?,clock_timestamp()+interval '1 hour') RETURNING id""",
            Long::class.java, generation, session, team, membership, "a".repeat(64))!!
        val photo = jdbc.queryForObject("""INSERT INTO team_attendance_photos
            (upload_id,generation_id,session_id,team_id,uploader_membership_id,image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at)
            VALUES (?,?,?,?,?,'dev-review-photo','v1','image/jpeg',1,?,clock_timestamp(),clock_timestamp()) RETURNING id""",
            Long::class.java, upload, generation, session, team, membership, "a".repeat(64))!!
        jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?, '검증',true)", photo, membership)
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", user) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, user) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM team_attendance_photos WHERE id=?", Int::class.java, photo) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM team_attendance_photo_members WHERE photo_id=?", Int::class.java, photo) shouldBe 1

        val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('review-staff',crypt('dummy',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
        val actor = user(jdbc, "settlement")
        val actorMember = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, actor)!!
        val actorMembership = membership(jdbc, generation, actor, actorMember)
        val afterparty = jdbc.queryForObject("""INSERT INTO afterparties(generation_id,title,content,starts_at,deadline,created_by_staff_id,created_at)
            VALUES (?,'공유 뒤풀이','검증',clock_timestamp()+interval '2 days',clock_timestamp()+interval '1 day',?,clock_timestamp()) RETURNING id""",
            Long::class.java, generation, staff)!!
        val recipient = jdbc.queryForObject("""INSERT INTO afterparty_recipients(afterparty_id,generation_id,membership_id,user_id,role_at_creation)
            VALUES (?,?,?,?,'PLAYER') RETURNING id""", Long::class.java, afterparty, generation, actorMembership, actor)!!
        val settlement = jdbc.queryForObject("""INSERT INTO afterparty_settlements
            (afterparty_id,creator_recipient_id,creator_user_id,creator_membership_id,total_amount,per_person_amount,bank,encrypted_account_payload,created_at,updated_at)
            VALUES (?,?,?,?,1000,1000,'HANA',decode('00','hex'),clock_timestamp(),clock_timestamp()) RETURNING id""",
            Long::class.java, afterparty, recipient, actor, actorMembership)!!
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", actor) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, actor) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM afterparty_settlements WHERE id=?", Int::class.java, settlement) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM afterparty_recipients WHERE id=?", Int::class.java, recipient) shouldBe 1

        val participant = user(jdbc, "participant")
        val participantMember = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, participant)!!
        val participantMembership = membership(jdbc, generation, participant, participantMember)
        val participantRecipient = jdbc.queryForObject("""INSERT INTO afterparty_recipients
            (afterparty_id,generation_id,membership_id,user_id,role_at_creation)
            VALUES (?,?,?,?,'PLAYER') RETURNING id""", Long::class.java,
            afterparty, generation, participantMembership, participant)!!
        val settlementRecipient = jdbc.queryForObject("""INSERT INTO afterparty_settlement_recipients
            (settlement_id,afterparty_id,afterparty_recipient_id,user_id,membership_id,status_changed_at,added_at)
            VALUES (?,?,?,?,?,clock_timestamp(),clock_timestamp()) RETURNING id""", Long::class.java,
            settlement, afterparty, participantRecipient, participant, participantMembership)!!
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", participant) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, participant) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM afterparty_settlement_recipients WHERE id=?", Int::class.java, settlementRecipient) shouldBe 1

        val otherActor = user(jdbc, "audit")
        jdbc.update("""INSERT INTO afterparty_settlement_change_histories
            (settlement_id,actor_user_id,revision,changed_fields,changed_at)
            VALUES (?,?,1,'bank',clock_timestamp())""", settlement, otherActor)
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", otherActor) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, otherActor) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM afterparty_settlement_change_histories WHERE actor_user_id=?", Int::class.java, otherActor) shouldBe 1

        val paymentActor = user(jdbc, "payment")
        jdbc.update("""INSERT INTO afterparty_settlement_payment_histories
            (recipient_id,actor_user_id,previous_status,status,changed_at,activation_generation)
            VALUES (?,?,'UNPAID','PAID',clock_timestamp(),0)""", settlementRecipient, paymentActor)
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", paymentActor) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, paymentActor) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM afterparty_settlement_payment_histories WHERE actor_user_id=?", Int::class.java, paymentActor) shouldBe 1

        val imageOwner = user(jdbc, "image")
        jdbc.update("""INSERT INTO settlement_image_uploads
            (image_key,owner_user_id,afterparty_id,content_type,size_bytes,checksum_sha256,reserved_until)
            VALUES ('dev-review-settlement-image',?,?,'image/jpeg',1,?,clock_timestamp()+interval '1 hour')""",
            imageOwner, afterparty, "b".repeat(44))
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", imageOwner) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, imageOwner) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM settlement_image_uploads WHERE owner_user_id=?", Int::class.java, imageOwner) shouldBe 1
    }

    test("보고와 인증·알림 손자 행은 삭제되고 Apple credential과 다른 사용자는 보존된다") {
        val (url, jdbc) = database()
        devFlyway(url).migrate()
        val generation = jdbc.queryForObject("""INSERT INTO generations(number,name,activity_started_at,activity_ended_at)
            VALUES (99103,'복합 경로','2600-01-01','2600-12-31') RETURNING id""", Long::class.java)!!
        val staff = jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES ('complex-staff',crypt('dummy',gen_salt('bf',12))) RETURNING id", Long::class.java)!!
        val user = user(jdbc, "complex")
        val other = user(jdbc, "other")
        val member = jdbc.queryForObject("INSERT INTO members(user_id) VALUES (?) RETURNING id", Long::class.java, user)!!
        val membership = membership(jdbc, generation, user, member)
        val session = jdbc.queryForObject("""INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at)
            VALUES (?,'복합 세션','TEAM',clock_timestamp(),clock_timestamp()+interval '1 hour') RETURNING id""", Long::class.java, generation)!!
        val report = jdbc.queryForObject("""INSERT INTO attendance_reports
            (generation_id,membership_id,reporting_week_start,resolution_status,submitted_at)
            VALUES (?,?,DATE '2026-11-21','PENDING',clock_timestamp()) RETURNING id""", Long::class.java, generation, membership)!!
        jdbc.update("INSERT INTO attendance_report_items(attendance_report_id,report_type,reason) VALUES (?,'LATE','검증')", report)
        val history = jdbc.queryForObject("""INSERT INTO attendance_report_histories
            (attendance_report_id,generation_id,resolution_status,change_reason,changed_by_staff_id,changed_at)
            VALUES (?,?,'PENDING','검증',?,clock_timestamp()) RETURNING id""", Long::class.java, report, generation, staff)!!
        jdbc.update("INSERT INTO attendance_report_history_items(attendance_report_history_id,report_type,reason) VALUES (?,'LATE','검증')", history)
        val submission = jdbc.queryForObject("""INSERT INTO attendance_report_submissions
            (generation_id,session_id,membership_id,report_type,reason)
            VALUES (?,?,?,'LATE','검증') RETURNING id""", Long::class.java, generation, session, membership)!!
        jdbc.update("""INSERT INTO attendance_event_log
            (generation_id,session_id,membership_id,event_type,occurred_at,legacy,report_submission_id)
            VALUES (?,?,?,'REPORT_SUBMITTED',clock_timestamp(),false,?)""", generation, session, membership, submission)

        val sessionId = java.util.UUID.randomUUID()
        jdbc.update("""INSERT INTO auth_sessions
            (session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at)
            VALUES (?,?,?,?,clock_timestamp()+interval '1 hour',clock_timestamp()+interval '1 day')""",
            sessionId, user, "a".repeat(64), "b".repeat(64))
        val device = jdbc.queryForObject("""INSERT INTO notification_device_registrations
            (user_id,session_id,installation_digest,token_digest,installation_ciphertext,token_ciphertext,platform,updated_at)
            VALUES (?,?,?,?,decode('00','hex'),decode('01','hex'),'IOS',clock_timestamp()) RETURNING id""",
            Long::class.java, user, sessionId, "c".repeat(64), "d".repeat(64))!!
        val job = jdbc.queryForObject("""INSERT INTO notification_jobs
            (staff_id,idempotency_key,request_fingerprint,content,target_role,status,created_at)
            VALUES (?,'complex-job',?,'검증','ALL_USERS','QUEUED',clock_timestamp()) RETURNING id""",
            Long::class.java, staff, "e".repeat(64))!!
        val recipient = jdbc.queryForObject("""INSERT INTO notification_recipients(job_id,user_id,created_at)
            VALUES (?,?,clock_timestamp()) RETURNING id""", Long::class.java, job, user)!!
        val delivery = jdbc.queryForObject("""INSERT INTO notification_deliveries
            (job_id,recipient_id,registration_id,status,created_at)
            VALUES (?,?,?,'PENDING',clock_timestamp()) RETURNING id""", Long::class.java, job, recipient, device)!!
        jdbc.update("""INSERT INTO notification_delivery_attempts
            (delivery_id,attempt_number,lease_owner,claimed_at)
            VALUES (?,1,?,clock_timestamp())""", delivery, java.util.UUID.randomUUID())

        val post = jdbc.queryForObject("""INSERT INTO posts
            (generation_id,author_staff_id,category_code,title,content_markdown,published_at,audience_kind,audience_group)
            VALUES (?,?,'SESSION','검증 공지','내용',clock_timestamp(),'GROUP','ALL_USERS') RETURNING id""",
            Long::class.java, generation, staff)!!
        jdbc.update("INSERT INTO post_recipients(post_id,user_id,name_at_publish) VALUES (?,?,'검증 회원')", post, user)
        jdbc.update("INSERT INTO post_acknowledgements(post_id,user_id,acknowledged_at) VALUES (?,?,clock_timestamp())", post, user)
        val postJob = jdbc.queryForObject("""INSERT INTO post_push_jobs
            (post_id,title_at_publish,status,created_at,recipient_count)
            VALUES (?,'검증 공지','QUEUED',clock_timestamp(),1) RETURNING id""", Long::class.java, post)!!
        jdbc.update("INSERT INTO post_push_recipients(job_id,user_id) VALUES (?,?)", postJob, user)
        val postDelivery = jdbc.queryForObject("""INSERT INTO post_push_deliveries
            (job_id,user_id,registration_id,status,created_at)
            VALUES (?,?,?,'PENDING',clock_timestamp()) RETURNING id""", Long::class.java, postJob, user, device)!!
        jdbc.update("""INSERT INTO post_push_delivery_attempts(delivery_id,attempt_number,lease_owner,claimed_at)
            VALUES (?,1,?,clock_timestamp())""", postDelivery, java.util.UUID.randomUUID())

        val appleAttempt = java.util.UUID.randomUUID()
        jdbc.update("""INSERT INTO apple_credentials
            (attempt_id,primary_app_id,oidc_subject,client_id,user_id,verified_auth_at,encrypted_refresh_token,state)
            VALUES (?,'test-app','credential-only','test-client',?,clock_timestamp(),decode('00','hex'),'ACTIVE')""",
            appleAttempt, user)
        jdbc.update("DELETE FROM users WHERE id=?", user) shouldBe 1
        listOf(
            "attendance_reports" to "id = $report",
            "attendance_report_items" to "attendance_report_id = $report",
            "attendance_report_histories" to "id = $history",
            "attendance_report_history_items" to "attendance_report_history_id = $history",
            "attendance_report_submissions" to "id = $submission",
            "attendance_event_log" to "report_submission_id = $submission",
            "auth_sessions" to "session_id = '$sessionId'",
            "notification_device_registrations" to "id = $device",
            "notification_recipients" to "id = $recipient",
            "notification_deliveries" to "id = $delivery",
            "notification_delivery_attempts" to "delivery_id = $delivery",
            "post_recipients" to "post_id = $post AND user_id = $user",
            "post_acknowledgements" to "post_id = $post AND user_id = $user",
            "post_push_recipients" to "job_id = $postJob AND user_id = $user",
            "post_push_deliveries" to "id = $postDelivery",
            "post_push_delivery_attempts" to "delivery_id = $postDelivery",
        ).forEach { (table, condition) ->
            jdbc.queryForObject("SELECT COUNT(*) FROM $table WHERE $condition", Int::class.java) shouldBe 0
        }
        jdbc.queryForObject("SELECT user_id FROM apple_credentials WHERE attempt_id=?", Long::class.java, appleAttempt) shouldBe null
        jdbc.queryForObject("SELECT COUNT(*) FROM apple_credentials WHERE attempt_id=?", Int::class.java, appleAttempt) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, other) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM generations WHERE id=?", Int::class.java, generation) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM sessions WHERE id=?", Int::class.java, session) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM notification_jobs WHERE id=?", Int::class.java, job) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM posts WHERE id=?", Int::class.java, post) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM post_push_jobs WHERE id=?", Int::class.java, postJob) shouldBe 1
    }

    test("활성 Apple identity가 연결된 사용자는 기존 CHECK 제약으로 물리 삭제가 차단된다") {
        val (url, jdbc) = database()
        devFlyway(url).migrate()
        val user = user(jdbc, "apple-identity")
        jdbc.update("""INSERT INTO apple_identity_states
            (primary_app_id,oidc_subject,user_id,generation_started_at)
            VALUES ('review-app','review-subject',?,clock_timestamp())""", user)
        shouldThrow<DataIntegrityViolationException> { jdbc.update("DELETE FROM users WHERE id=?", user) }
        jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Int::class.java, user) shouldBe 1
        jdbc.queryForObject("SELECT COUNT(*) FROM apple_identity_states WHERE user_id=?", Int::class.java, user) shouldBe 1
    }

    test("예상과 다른 개인 FK 정의는 36개 변경 전에 dev migration 전체를 중단한다") {
        val (url, jdbc) = database()
        defaultFlyway(url).migrate()
        jdbc.execute("ALTER TABLE members DROP CONSTRAINT fk_members_user, ADD CONSTRAINT fk_members_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE SET NULL")
        shouldThrow<FlywayException> { devFlyway(url).migrate() }
        jdbc.queryForObject("SELECT confdeltype::text FROM pg_constraint WHERE conname='fk_members_user'", String::class.java) shouldBe "n"
        jdbc.queryForObject("SELECT confdeltype::text FROM pg_constraint WHERE conname='fk_memberships_user'", String::class.java) shouldBe "a"
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql' AND success", Int::class.java) shouldBe 0
    }

    test("공유 FK 정의가 달라지면 개인 FK 변경 전에 dev migration을 중단한다") {
        val (url, jdbc) = database()
        defaultFlyway(url).migrate()
        jdbc.execute("""ALTER TABLE team_attendance_photo_members
            DROP CONSTRAINT team_attendance_photo_members_membership_id_fkey,
            ADD CONSTRAINT team_attendance_photo_members_membership_id_fkey
            FOREIGN KEY(membership_id) REFERENCES memberships(id) ON DELETE CASCADE""")
        shouldThrow<FlywayException> { devFlyway(url).migrate() }
        jdbc.queryForObject("SELECT confdeltype::text FROM pg_constraint WHERE conname='fk_memberships_user'", String::class.java) shouldBe "a"
        jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%.devsql' AND success", Int::class.java) shouldBe 0
    }

    test("dev flag는 정확한 dev 환경에서만 활성화되고 잘못된 값은 거절된다") {
        devCascadeEnabled("dev", "true") shouldBe true
        devCascadeEnabled("dev", null) shouldBe false
        devCascadeEnabled("prod", "false") shouldBe false
        shouldThrow<IllegalArgumentException> { devCascadeEnabled("prod", "true") }
        shouldThrow<IllegalArgumentException> { devCascadeEnabled(null, "true") }
        shouldThrow<IllegalArgumentException> { devCascadeEnabled("dev", "yes") }
    }
})

private fun user(jdbc: JdbcTemplate, suffix: String): Long = jdbc.queryForObject(
    "INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('검증 회원',?,'GOOGLE',?) RETURNING id",
    Long::class.java, "+8210${suffix.hashCode().toUInt().toString().takeLast(8).padStart(8, '0')}", "cascade-$suffix",
)!!

private fun membership(jdbc: JdbcTemplate, generation: Long, user: Long, member: Long): Long = jdbc.queryForObject(
    """INSERT INTO memberships(user_id,generation_id,member_id,joined_as,status,joined_at,status_changed_at)
       VALUES (?,?,?,'PLAYER','PLAYER',clock_timestamp(),clock_timestamp()) RETURNING id""",
    Long::class.java, user, generation, member,
)!!
