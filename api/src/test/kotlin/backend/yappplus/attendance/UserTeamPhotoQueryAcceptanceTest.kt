package backend.yappplus.attendance

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.*
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@SpringBootTest(classes = [YappplusApplication::class])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, UserTeamQueryTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class UserTeamPhotoQueryAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val txManager: PlatformTransactionManager,
    private val storage: UserTeamQueryTestStorage,
) : BehaviorSpec({
    fun isolated(test: (PhotoQueryFixture) -> Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        storage.fail = false
        try { test(photoQueryFixture(jdbc)) } finally { tx.setRollbackOnly() }
    }
    fun request(f: PhotoQueryFixture, user: Int = 1) = mvc.perform(get("/api/sessions/${f.session}/team-attendance-photos")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[user]}"))

    val progressPath = "/api/sessions/current-week/team-attendance-photos"
    fun progress(f: PhotoQueryFixture, user: Int = 1) = mvc.perform(
        get(progressPath).header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[user]}"),
    )

    fun activate(f: PhotoQueryFixture) {
        jdbc.update("UPDATE generations SET activity_started_at='2026-11-01', activity_ended_at='2026-12-31' WHERE id=?", f.generation)
        jdbc.update("UPDATE sessions SET starts_at='2026-11-23T01:00:00Z', ends_at='2026-11-23T03:00:00Z' WHERE id=?", f.session)
    }

    fun addSession(f: PhotoQueryFixture, start: String, end: String, type: String = "TEAM"): Long =
        jdbc.queryForObject(
            """INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at,location_name)
                VALUES (?,'다른 세션',?,?::timestamptz,?::timestamptz,?) RETURNING id""",
            Long::class.java, f.generation, type, start, end, if (type == "REGULAR") "정규 세션 장소" else null,
        )!!

    given("이번 주 팀 세션 인증 현황") {
        then("진행 중 팀 세션을 고르고 승인 팀과 제출자의 직군을 팀 ID 순서로 반환한다") {
            isolated { f ->
                activate(f)
                addSession(f, "2026-11-22T01:00:00Z", "2026-11-22T03:00:00Z")
                addSession(f, "2026-11-23T01:30:00Z", "2026-11-23T03:00:00Z", "REGULAR")
                addSession(f, "2026-11-23T05:00:00Z", "2026-11-23T07:00:00Z")
                val photo = f.photo()
                jdbc.update("UPDATE team_attendance_photos SET status='APPROVED' WHERE id=?", photo)
                jdbc.update("UPDATE memberships SET position='DESIGN' WHERE id=?", f.members[0])
                f.photo(teamId = f.otherTeam, uploaderIndex = 2, roster = listOf(f.members[2]))
                jdbc.update("INSERT INTO teams(generation_id,name,deleted_at) VALUES (?,'삭제된 팀',now())", f.generation)

                progress(f).andExpect(status().isOk).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().json(
                        """{"sessionId":${f.session},"sessionName":"조회 세션","approvedTeamCount":1,"totalTeamCount":2,
                        "teams":[{"teamId":${f.team},"teamName":"사진 팀","approved":true,"uploaderPosition":"DESIGN"},
                        {"teamId":${f.otherTeam},"teamName":"다른 팀","approved":false,"uploaderPosition":null}]}""",
                        org.springframework.test.json.JsonCompareMode.STRICT,
                    ))
            }
        }

        then("진행 중인 팀 세션이 없으면 최근 종료 세션을 고르고 시작 전과 이전 주 세션만 남으면 404를 반환한다") {
            isolated { f ->
                activate(f)
                jdbc.update("UPDATE sessions SET starts_at='2026-11-22T01:00:00Z', ends_at='2026-11-22T04:00:00Z' WHERE id=?", f.session)
                val recent = addSession(f, "2026-11-23T00:00:00Z", "2026-11-23T02:00:00Z")
                addSession(f, "2026-11-23T02:00:01Z", "2026-11-23T05:00:00Z")
                addSession(f, "2026-11-29T03:00:00Z", "2026-11-29T05:00:00Z")
                addSession(f, "2026-11-21T14:00:00Z", "2026-11-23T05:00:00Z")
                progress(f).andExpect(status().isOk).andExpect(jsonPath("$.sessionId").value(recent))
                jdbc.update("UPDATE sessions SET deleted_at=now() WHERE id IN (?,?)", f.session, recent)
                progress(f).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("TEAM_PHOTO_NOT_FOUND"))
            }
        }

        then("같은 기수 STAFF는 조회할 수 있고 다른 기수 STAFF와 미인증 사용자는 거절한다") {
            isolated { f ->
                activate(f)
                jdbc.update("UPDATE memberships SET team_id=NULL, joined_as='STAFF', status='STAFF' WHERE id=?", f.members[1])
                jdbc.update("UPDATE members SET role='STAFF' WHERE user_id=?", f.users[1])
                progress(f).andExpect(status().isOk)
                val otherGeneration = jdbc.queryForObject(
                    "INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21602,'다른 기수','2160-01-01','2160-06-30') RETURNING id", Long::class.java,
                )!!
                jdbc.update("UPDATE memberships SET generation_id=? WHERE id=?", otherGeneration, f.members[1])
                progress(f).andExpect(status().isForbidden)
                    .andExpect(jsonPath("$.code").value("TEAM_PHOTO_PROGRESS_NOT_ELIGIBLE"))
                mvc.perform(get(progressPath)).andExpect(status().isUnauthorized)
            }
        }

        then("생성 OpenAPI에 인증과 응답 스키마를 공개한다") {
            val operation = "$.paths['$progressPath'].get"
            mvc.perform(get("/v3/api-docs")).andExpect(status().isOk)
                .andExpect(jsonPath("$operation.security[0].userBearerAuth").exists())
                .andExpect(jsonPath("$operation.responses['200'].content['application/json'].schema['\$ref']")
                    .value("#/components/schemas/CurrentWeekTeamPhotoProgressResponse"))
                .andExpect(jsonPath("$operation.responses['403'].description",
                    org.hamcrest.Matchers.containsString("TEAM_PHOTO_PROGRESS_NOT_ELIGIBLE")))
        }
    }

    given("제출 당시 팀원 명단과 현재 PLAYER 사용자") {
        then("미선택 팀원도 사진과 업로드 주체 및 선택 인원을 조회한다") {
            isolated { f ->
                val photo = f.photo()
                request(f).andExpect(status().isOk).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.photo.photoId").value(photo))
                    .andExpect(jsonPath("$.photo.teamName").value("사진 팀"))
                    .andExpect(jsonPath("$.photo.status").value("PENDING"))
                    .andExpect(jsonPath("$.photo.rejectionReason").value(null as Any?))
                    .andExpect(jsonPath("$.photo.imageUrl").value("https://photo.example.test/version-1"))
                    .andExpect(jsonPath("$.photo.imageUrlExpiresAt").value("2026-11-23T02:05:00Z"))
                    .andExpect(jsonPath("$.photo.uploadedTime").value("10:59"))
                    .andExpect(jsonPath("$.photo.uploadedAt").value("2026-11-23T01:59:00Z"))
                    .andExpect(jsonPath("$.photo.submittedAt").value("2026-11-23T02:00:00Z"))
                    .andExpect(jsonPath("$.photo.uploader.userId").value(f.users[0]))
                    .andExpect(jsonPath("$.photo.uploader.name").value("사진 회원0"))
                    .andExpect(jsonPath("$.photo.selectedMemberCount").value(1))
                    .andExpect(jsonPath("$.photo.selectedMe").value(false))
                request(f, user = 0).andExpect(status().isOk)
                    .andExpect(jsonPath("$.photo.selectedMe").value(true))
                    .andExpect(jsonPath("$.photo.record").doesNotExist())
                    .andExpect(jsonPath("$.photo.imageKey").doesNotExist())
                    .andExpect(jsonPath("$.photo.members").doesNotExist())
            }
        }
        then("업로더가 탈퇴해도 다른 팀원은 메타데이터를 보되 업로더 이름은 숨긴다") {
            isolated { f ->
                f.photo()
                jdbc.update("UPDATE users SET deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), f.users[0])
                request(f).andExpect(status().isOk)
                    .andExpect(jsonPath("$.photo.uploader.name").value(null as Any?))
                    .andExpect(jsonPath("$.photo.selectedMemberCount").value(1))
            }
        }
        then("대기·승인에는 저장 사유가 있어도 숨기고 거절에는 저장된 사유만 보인다") {
            isolated { f ->
                val photo = f.photo()
                jdbc.update("UPDATE team_attendance_photos SET decision_reason='이전 내부 사유' WHERE id=?", photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.status").value("PENDING"))
                    .andExpect(jsonPath("$.photo.rejectionReason").value(null as Any?))
                jdbc.update("UPDATE team_attendance_photos SET status='APPROVED' WHERE id=?", photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.status").value("APPROVED"))
                    .andExpect(jsonPath("$.photo.rejectionReason").value(null as Any?))
                jdbc.update("UPDATE team_attendance_photos SET status='REJECTED', decision_reason='얼굴 확인 불가' WHERE id=?", photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.status").value("REJECTED"))
                    .andExpect(jsonPath("$.photo.rejectionReason").value("얼굴 확인 불가"))
                jdbc.update("UPDATE team_attendance_photos SET decision_reason=NULL WHERE id=?", photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.rejectionReason").value(null as Any?))
            }
        }
        then("팀 이동은 기존 스냅샷 열람을 유지하고 신규 합류자는 과거 사진에 접근하지 못한다") {
            isolated { f ->
                f.photo()
                jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", f.otherTeam, f.members[1])
                request(f).andExpect(status().isOk)
                jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", f.team, f.members[2])
                request(f, 2).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("TEAM_PHOTO_NOT_ELIGIBLE"))
            }
        }
        then("같은 팀 최신 사진 명단에서 제외되면 과거 거절 사진으로 되돌아가지 않는다") {
            isolated { f ->
                val old = f.photo()
                jdbc.update("UPDATE team_attendance_photos SET status='REJECTED',submitted_at=? WHERE id=?", Timestamp.from(QUERY_NOW.minusSeconds(30)), old)
                f.photo(roster = listOf(f.members[0]))
                request(f).andExpect(status().isForbidden)
            }
        }
        then("본인 팀 미제출은 다른 팀 사진이나 업로드 예약만 있어도 null이다") {
            isolated { f ->
                f.photo(teamId = f.otherTeam, uploaderIndex = 2, roster = listOf(f.members[2]))
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo").value(null as Any?))
                f.reserve()
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo").value(null as Any?))
            }
        }
        then("다른 기수 세션은 차단하고 다른 세션의 사진은 현재 세션에 섞지 않는다") {
            isolated { f ->
                val otherGeneration = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21602,'다른 기수','2161-01-01','2161-06-30') RETURNING id", Long::class.java)!!
                val foreignSession = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'다른 기수 세션','TEAM','2161-01-10T05:00:00Z','2161-01-10T09:00:00Z') RETURNING id", Long::class.java, otherGeneration)!!
                mvc.perform(get("/api/sessions/$foreignSession/team-attendance-photos").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[1]}"))
                    .andExpect(status().isForbidden)
                val sameGenerationSession = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'다른 주 세션','TEAM','2160-01-12T05:00:00Z','2160-01-12T09:00:00Z') RETURNING id", Long::class.java, f.generation)!!
                f.copy(session = sameGenerationSession).photo()
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo").value(null as Any?))
            }
        }
        then("교체 사진 대신 최신 사진을 반환하고 6개월 만료나 삭제 시 URL만 제거한다") {
            isolated { f ->
                val old = f.photo()
                jdbc.update("UPDATE team_attendance_photos SET status='REPLACED' WHERE id=?", old)
                val photo = f.photo()
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.photoId").value(photo))
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at=? WHERE id=?", Timestamp.from(Instant.parse("2026-05-23T02:00:00Z")), photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.imageUrl").value(null as Any?))
                    .andExpect(jsonPath("$.photo.imageUrlExpiresAt").value(null as Any?))
                jdbc.update("UPDATE team_attendance_photos SET uploaded_at=?,deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), Timestamp.from(QUERY_NOW), photo)
                request(f).andExpect(status().isOk).andExpect(jsonPath("$.photo.imageUrl").value(null as Any?))
            }
        }
        then("탈퇴나 PLAYER 자격 상실 및 다른 기수 사용자는 사진을 조회하지 못한다") {
            isolated { f ->
                f.photo()
                jdbc.update("UPDATE memberships SET status='OB' WHERE id=?", f.members[1])
                request(f).andExpect(status().isForbidden)
                jdbc.update("UPDATE memberships SET status='PLAYER' WHERE id=?", f.members[1])
                jdbc.update("UPDATE users SET deleted_at=? WHERE id=?", Timestamp.from(QUERY_NOW), f.users[1])
                request(f).andExpect(status().isForbidden)
                jdbc.update("DELETE FROM auth_sessions WHERE user_id=?", f.users[1])
                request(f).andExpect(status().isUnauthorized)
                val otherGeneration = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21602,'다른 기수','2161-01-01','2161-06-30') RETURNING id", Long::class.java)!!
                jdbc.update("UPDATE memberships SET team_id=NULL,generation_id=? WHERE id=?", otherGeneration, f.members[2])
                request(f, 2).andExpect(status().isForbidden)
            }
        }
        then("미인증 없는 세션 정규 세션 팀 없음과 저장소 실패를 구분한다") {
            isolated { f ->
                mvc.perform(get("/api/sessions/${f.session}/team-attendance-photos")).andExpect(status().isUnauthorized)
                mvc.perform(get("/api/sessions/9223372036854775807/team-attendance-photos").header(HttpHeaders.AUTHORIZATION, "Bearer ${f.tokens[1]}"))
                    .andExpect(status().isNotFound)
                jdbc.update("UPDATE sessions SET session_type='REGULAR',location_name='장소' WHERE id=?", f.session)
                request(f).andExpect(status().isConflict)
                jdbc.update("UPDATE sessions SET session_type='TEAM',location_name=NULL WHERE id=?", f.session)
                jdbc.update("UPDATE memberships SET team_id=NULL WHERE id=?", f.members[1])
                request(f).andExpect(status().isForbidden)
                jdbc.update("UPDATE memberships SET team_id=? WHERE id=?", f.team, f.members[1])
                f.photo(); storage.fail = true
                request(f).andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.code").value("TEAM_PHOTO_STORAGE_FAILED"))
            }
        }
    }
})

internal val QUERY_NOW: Instant = Instant.parse("2026-11-23T02:00:00Z")
internal fun queryHash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

internal data class PhotoQueryFixture(val jdbc: JdbcTemplate, val generation: Long, val session: Long, val team: Long,
    val otherTeam: Long, val users: List<Long>, val members: List<Long>, val tokens: List<String>) {
    fun reserve(teamId: Long = team, uploaderIndex: Int = 0): Pair<Long, String> {
        val key = "test-photo-${UUID.randomUUID()}"
        val id = jdbc.queryForObject("""INSERT INTO team_attendance_photo_uploads(generation_id,session_id,team_id,uploader_membership_id,
            image_key,content_type,size_bytes,checksum_sha256,expires_at) VALUES (?,?,?, ?,?,'image/png',1,?,?) RETURNING id""", Long::class.java,
            generation, session, teamId, members[uploaderIndex], key, "a".repeat(64), Timestamp.from(QUERY_NOW.plusSeconds(300)))!!
        return id to key
    }
    fun photo(teamId: Long = team, uploaderIndex: Int = 0, roster: List<Long> = members.take(2)): Long {
        val upload = reserve(teamId, uploaderIndex)
        val photo = jdbc.queryForObject("""INSERT INTO team_attendance_photos(upload_id,generation_id,session_id,team_id,uploader_membership_id,
            image_key,object_version_id,content_type,size_bytes,checksum_sha256,uploaded_at,submitted_at)
            VALUES (?,?,?,?,?,?,'version-1','image/png',1,?,?,?) RETURNING id""", Long::class.java,
            upload.first, generation, session, teamId, members[uploaderIndex], upload.second, "a".repeat(64),
            Timestamp.from(QUERY_NOW.minusSeconds(60)), Timestamp.from(QUERY_NOW))!!
        roster.forEach { member -> jdbc.update("INSERT INTO team_attendance_photo_members(photo_id,membership_id,user_name,selected) VALUES (?,?,'팀원',?)", photo, member, member == members[uploaderIndex]) }
        return photo
    }
}
internal fun photoQueryFixture(jdbc: JdbcTemplate): PhotoQueryFixture {
    val generation = jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (21601,'조회 기수','2160-01-01','2160-06-30') RETURNING id", Long::class.java)!!
    val session = jdbc.queryForObject("INSERT INTO sessions(generation_id,name,session_type,starts_at,ends_at) VALUES (?,'조회 세션','TEAM','2160-01-05T05:00:00Z','2160-01-05T09:00:00Z') RETURNING id", Long::class.java, generation)!!
    fun team(name: String) = jdbc.queryForObject("INSERT INTO teams(generation_id,name) VALUES (?,?) RETURNING id", Long::class.java, generation, name)!!
    val team = team("사진 팀"); val other = team("다른 팀")
    val users = (0..2).map { index -> jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES (?,?,'GOOGLE',?) RETURNING id", Long::class.java,
        "사진 회원$index", "+82107777${index.toString().padStart(4,'0')}", UUID.randomUUID().toString())!! }
    users.forEach { jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',CURRENT_TIMESTAMP)", it) }
    val members = users.mapIndexed { index, user -> jdbc.queryForObject("INSERT INTO memberships(user_id,generation_id,joined_as,status,team_id,position,joined_at,status_changed_at) VALUES (?,?,'PLAYER','PLAYER',?,'SERVER',now(),now()) RETURNING id", Long::class.java, user, generation, if (index < 2) team else other)!! }
    val tokens = users.map { user ->
        val token = "test-query-${UUID.randomUUID()}"
        jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)", UUID.randomUUID(), user, queryHash(token), queryHash("refresh-$token"), Timestamp.from(QUERY_NOW.plusSeconds(3600)), Timestamp.from(QUERY_NOW.plusSeconds(7200)))
        token
    }
    return PhotoQueryFixture(jdbc, generation, session, team, other, users, members, tokens)
}
@TestConfiguration(proxyBeanMethods = false)
internal class UserTeamQueryTestConfiguration {
    @Bean @Primary fun queryClock(): Clock = Clock.fixed(QUERY_NOW, ZoneOffset.UTC)
    @Bean @Primary fun queryStorage() = UserTeamQueryTestStorage()
}
internal class UserTeamQueryTestStorage : TeamPhotoStoragePort {
    var fail = false
    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String {
        if (fail) throw TeamPhotoStorageException()
        check(ttl > Duration.ZERO && ttl <= Duration.ofMinutes(5))
        return "https://photo.example.test/$versionId"
    }
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl = error("사용하지 않음")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("사용하지 않음")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("사용하지 않음")
    override fun deleteAllVersions(imageKey: String) = error("사용하지 않음")
}
