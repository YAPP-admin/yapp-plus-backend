package backend.yappplus.post

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.post.application.InspectedPostImage
import backend.yappplus.post.application.PostImageStoragePort
import backend.yappplus.post.application.PresignedPostImageDownload
import backend.yappplus.post.application.PresignedPostImageUpload
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@SpringBootTest(classes=[YappplusApplication::class],properties=[
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class, PlainTextPostImageStorageConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class PostPlainTextImageAcceptanceTest @Autowired constructor(
    private val mvc: MockMvc,
    private val jdbc: JdbcTemplate,
    private val mapper: ObjectMapper,
    private val staffAuth: StaffAuthenticationService,
    private val txManager: PlatformTransactionManager,
    private val storage: PlainTextPostImageStorage,
) : BehaviorSpec({
    fun isolated(test:(Long,String,String)->Unit) = TransactionTemplate(txManager).executeWithoutResult { tx ->
        try {
            val marker=UUID.randomUUID().toString()
            val login="plain-post-$marker"
            val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id",Long::class.java,login)!!
            val gen=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'일반 본문 기수',?,?) RETURNING id",Long::class.java,
                410000+staff.toInt(),LocalDate.of(2350,1,1),LocalDate.of(2350,6,30))!!
            val user=jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('일반 본문 독자',?,'GOOGLE',?) RETURNING id",Long::class.java,
                "+8210"+(10000000+staff%89999999).toString(),"plain-post-$marker")!!
            jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now())",user)
            val userToken="plain-user-$marker"
            jdbc.update("INSERT INTO auth_sessions(session_id,user_id,access_token_hash,refresh_token_hash,access_expires_at,refresh_expires_at) VALUES (?,?,?,?,?,?)",
                UUID.randomUUID(),user,plainPostHash(userToken),plainPostHash("refresh-$marker"),Timestamp.from(Instant.now().plusSeconds(3600)),Timestamp.from(Instant.now().plusSeconds(7200)))
            val staffToken=staffAuth.login(StaffLoginCommand(login,"test-password")).accessToken
            test(gen,staffToken,userToken)
        } finally { storage.invalidMetadata=false; tx.setRollbackOnly() }
    }
    fun upload(gen:Long,token:String,filename:String):String {
        val body=mapper.writeValueAsString(mapOf("filename" to filename,"contentType" to "image/jpeg","sizeBytes" to 3,"checksumSha256" to ("A".repeat(43)+"=")))
        val response=mvc.perform(post("/api/admin/generations/$gen/post-images/presign").header("Authorization","Bearer $token").contentType("application/json").content(body))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return mapper.readTree(response).path("imageKey").asText()
    }
    fun createBody(text:String,keys:List<String>)=mapper.writeValueAsString(mapOf("type" to "SESSION","audience" to mapOf("type" to "GROUP","target" to "ALL_USERS"),
        "title" to "일반 본문 공지","contentMarkdown" to text,"imageKeys" to keys))
    fun create(gen:Long,token:String,text:String,keys:List<String>,idempotencyKey:String)=mvc.perform(post("/api/admin/generations/$gen/posts")
        .header("Authorization","Bearer $token").header("Idempotency-Key",idempotencyKey).contentType("application/json").content(createBody(text,keys)))
    fun assertDetail(path:String,token:String,text:String,keys:List<String>) {
        val response=mvc.perform(get(path).header("Authorization","Bearer $token")).andExpect(status().isOk).andReturn().response.contentAsString
        val detail=mapper.readTree(response)
        detail.path("contentMarkdown").asText() shouldBe text
        detail.path("images").iterator().asSequence().map { it.path("imageKey").asText() }.toList() shouldBe keys
        detail.path("images").iterator().asSequence().map { it.path("displayOrder").asInt() }.toList() shouldBe keys.indices.toList()
    }
    given("과제 공지의 전체 직군과 개별 직군 선택") {
        then("ALL·생략·빈 배열·명시 전체는 같은 공지로 재시도되며 승인된 PLAYER만 수신한다") {
            isolated { gen, staff, _ ->
                val marker = UUID.randomUUID().toString()
                fun recipient(position: String, memberStatus: String = "APPROVED", role: String = "PLAYER") {
                    val user = jdbc.queryForObject(
                        "INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('과제 독자',?,'GOOGLE',?) RETURNING id",
                        Long::class.java, "+8210" + (20000000..89999999).random(), "assignment-$marker-$position-$role-$memberStatus",
                    )!!
                    jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,?,?, ?,?)", user, memberStatus, if (memberStatus == "APPROVED") "AUTOMATIC" else null, if (memberStatus == "APPROVED") role else null, if (memberStatus == "APPROVED") Timestamp.from(Instant.now()) else null)
                    jdbc.update("INSERT INTO memberships(user_id,generation_id,joined_as,status,position,joined_at,status_changed_at) VALUES (?,?,?,?,?,now(),now())", user, gen, role, role, position)
                }
                val positions = backend.yappplus.user.Position.entries.map { it.name }
                positions.forEach { recipient(it) }
                recipient("WEB", role = "OB")
                recipient("PM", memberStatus = "PENDING")
                val path = "/api/admin/generations/$gen/posts"
                fun create(choices: List<String>?, key: String) = mvc.perform(post(path)
                    .header("Authorization", "Bearer $staff").header("Idempotency-Key", key)
                    .contentType("application/json").content(mapper.writeValueAsString(mapOf(
                        "type" to "ASSIGNMENT", "audience" to buildMap<String, Any> {
                            put("type", "POSITION"); if (choices != null) put("positions", choices)
                        }, "title" to "전체 직군 과제", "contentMarkdown" to "과제 본문", "imageKeys" to emptyList<String>(),
                        "assignment" to mapOf("deadlineDate" to "2350-05-01", "submissionUrl" to "https://example.test/submit", "submissionLinkText" to "제출"),
                    ))))
                val id = mapper.readTree(create(listOf("ALL"), "all-$marker").andExpect(status().isCreated).andReturn().response.contentAsString).path("postId").asLong()
                listOf(null, emptyList(), positions, listOf("ALL", "WEB")).forEach { choices ->
                    create(choices, "all-$marker").andExpect(status().isCreated).andExpect(jsonPath("$.postId").value(id))
                }
                jdbc.queryForObject("SELECT count(*) FROM post_recipients WHERE post_id=?", Long::class.java, id) shouldBe 8
                jdbc.queryForList("SELECT position FROM post_audience_positions WHERE post_id=?", String::class.java, id).toSet() shouldBe positions.toSet()
                val detail = mvc.perform(get("$path/$id").header("Authorization", "Bearer $staff")).andExpect(status().isOk).andReturn().response.contentAsString
                mapper.readTree(detail).path("audience").path("positions").iterator().asSequence().map { it.asText() }.toSet() shouldBe positions.toSet()
                val webId = mapper.readTree(create(listOf("WEB"), "web-$marker").andExpect(status().isCreated).andReturn().response.contentAsString).path("postId").asLong()
                jdbc.queryForObject("SELECT count(*) FROM post_recipients WHERE post_id=?", Long::class.java, webId) shouldBe 1
            }
        }
        then("null·숫자·객체·미지원 직군과 GROUP의 ALL은 400으로 거절한다") {
            isolated { gen, staff, _ ->
                val path = "/api/admin/generations/$gen/posts"
                val invalidAudiences = listOf(
                    """{"type":"POSITION","positions":null}""",
                    """{"type":"POSITION","positions":[null]}""",
                    """{"type":"POSITION","positions":[0]}""",
                    """{"type":"POSITION","positions":[{}]}""",
                    """{"type":"POSITION","positions":["UNKNOWN"]}""",
                    """{"type":"GROUP","target":"ALL_USERS","positions":["ALL"]}""",
                )
                invalidAudiences.forEachIndexed { index, audience ->
                    val body = """{"type":"ASSIGNMENT","audience":$audience,"title":"과제","contentMarkdown":"본문","assignment":{"deadlineDate":"2350-05-01","submissionUrl":"https://example.test/submit","submissionLinkText":"제출"}}"""
                    mvc.perform(post(path).header("Authorization", "Bearer $staff").header("Idempotency-Key", "invalid-$index")
                        .contentType("application/json").content(body)).andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
                }
                jdbc.queryForObject("SELECT count(*) FROM posts WHERE generation_id=?", Long::class.java, gen) shouldBe 0
            }
        }
    }
    given("본문 참조가 없는 공지와 별도 첨부 이미지") {
        then("생성·사용자 상세·운영진 상세·수정에서 원문과 요청 배열 순서를 유지한다") {
            isolated { gen,staff,user ->
                val first=upload(gen,staff,"first.jpg");val second=upload(gen,staff,"second.jpg")
                val text="  일반 텍스트\\n**기호** post-image://등록하지않은키  "
                val result=create(gen,staff,text,listOf(second,first),"plain-create").andExpect(status().isCreated).andReturn()
                val id=mapper.readTree(result.response.contentAsString).path("postId").asLong()
                val admin="/api/admin/generations/$gen/posts/$id"
                assertDetail(admin,staff,text,listOf(second,first));assertDetail("/api/posts/$id",user,text,listOf(second,first))
                create(gen,staff,text,listOf(second,first),"plain-create").andExpect(status().isCreated).andExpect(jsonPath("$.postId").value(id))
                create(gen,staff,text,listOf(first,second),"plain-create").andExpect(status().isConflict).andExpect(jsonPath("$.code").value("POST_IDEMPOTENCY_CONFLICT"))
                val changed="수정 원문\npost-image://$second\npost-image://$first"
                mvc.perform(patch(admin).header("Authorization","Bearer $staff").contentType("application/json")
                    .content(mapper.writeValueAsString(mapOf("title" to "수정 제목","contentMarkdown" to changed,"imageKeys" to listOf(first,second)))))
                    .andExpect(status().isOk)
                assertDetail(admin,staff,changed,listOf(first,second));assertDetail("/api/posts/$id",user,changed,listOf(first,second))
                jdbc.queryForObject("SELECT count(*) FROM post_push_jobs WHERE post_id=?",Long::class.java,id) shouldBe 1
                jdbc.queryForObject("SELECT count(*) FROM notification_recipients WHERE post_id=?",Long::class.java,id) shouldBe 1
                jdbc.queryForObject("SELECT content_markdown FROM posts WHERE id=?",String::class.java,id) shouldBe changed
            }
        }
        then("본문 마커와 반대인 배열 순서가 그대로 저장되고 문자열만으로 첨부를 만들지 않는다") {
            isolated { gen,staff,user ->
                val first=upload(gen,staff,"a.jpg");val second=upload(gen,staff,"b.jpg")
                val text="![A](post-image://$first) ![B](post-image://$second)"
                val id=mapper.readTree(create(gen,staff,text,listOf(second,first),"reverse-markers").andExpect(status().isCreated).andReturn().response.contentAsString).path("postId").asLong()
                assertDetail("/api/posts/$id",user,text,listOf(second,first))
                val literal="post-image://존재하지않음"
                val textId=mapper.readTree(create(gen,staff,literal,emptyList(),"text-only").andExpect(status().isCreated).andReturn().response.contentAsString).path("postId").asLong()
                assertDetail("/api/posts/$textId",user,literal,emptyList())
            }
        }
        then("중복·개수 초과·파일 metadata 실패는 공지와 이미지 연결·푸시를 남기지 않는다") {
            isolated { gen,staff,_ ->
                val key=upload(gen,staff,"invalid.jpg")
                create(gen,staff,"일반 텍스트",listOf(key,key),"duplicate").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
                create(gen,staff,"일반 텍스트",(0..20).map { "key-$it" },"too-many").andExpect(status().isBadRequest)
                storage.invalidMetadata=true
                create(gen,staff,"일반 텍스트",listOf(key),"wrong-size").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_POST_IMAGE"))
                jdbc.queryForObject("SELECT count(*) FROM posts WHERE generation_id=?",Long::class.java,gen) shouldBe 0
                jdbc.queryForObject("SELECT count(*) FROM post_creation_requests WHERE generation_id=?",Long::class.java,gen) shouldBe 0
                jdbc.queryForObject("SELECT status FROM post_image_uploads WHERE storage_key=?",String::class.java,key) shouldBe "PENDING"
            }
        }
    }
})

private fun plainPostHash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

@TestConfiguration(proxyBeanMethods=false)
internal class PlainTextPostImageStorageConfiguration {
    @Bean @Primary fun plainTextPostStorage()=PlainTextPostImageStorage()
}
internal class PlainTextPostImageStorage : PostImageStoragePort {
    private val uploads=java.util.concurrent.ConcurrentHashMap<String,Pair<String,String>>()
    var invalidMetadata=false
    override fun presignPut(imageKey:String,contentType:String,checksumSha256:String,ttl:Duration):PresignedPostImageUpload {
        uploads[imageKey]=contentType to checksumSha256
        return PresignedPostImageUpload(imageKey,"https://post-images.example.test/upload",Instant.now().plus(ttl),emptyMap())
    }
    override fun inspect(imageKey:String):InspectedPostImage {
        val metadata=uploads.getValue(imageKey)
        return InspectedPostImage(metadata.first,if(invalidMetadata)4 else 3,metadata.second)
    }
    override fun readPrefix(imageKey:String,maximumBytes:Int)=byteArrayOf(0xFF.toByte(),0xD8.toByte(),0xFF.toByte())
    override fun presignGet(imageKey:String,ttl:Duration)=PresignedPostImageDownload("https://post-images.example.test/read/$imageKey",Instant.now().plus(ttl))
    override fun delete(imageKey:String)=Unit
}
