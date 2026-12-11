package backend.yappplus.post

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.staff.application.StaffAuthenticationService
import backend.yappplus.staff.application.StaffLoginCommand
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationContext
import org.springframework.web.context.request.WebRequestInterceptor
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import org.springframework.core.env.Environment

@SpringBootTest(classes=[YappplusApplication::class],properties=[
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.connection-timeout=1000",
    "yappplus.client.web-app-origin=https://web.example.test",
    "yappplus.client.cors-allowed-origins=https://web.example.test",
    "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class,PlainTextPostImageStorageConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AdminPostSingleConnectionAcceptanceTest @Autowired constructor(
    private val mvc:MockMvc,
    private val jdbc:JdbcTemplate,
    private val mapper:ObjectMapper,
    private val staffAuth:StaffAuthenticationService,
    private val environment:Environment,
    private val context:ApplicationContext,
):BehaviorSpec({
    given("외부 트랜잭션이 없는 단일 연결 풀의 운영진 공지 API") {
        then("type 생략과 ALL·세 필터 및 상세·수정이 기존 TEXT·이미지·과제 정보를 유지한다") {
            environment.getProperty("spring.datasource.hikari.maximum-pool-size",Int::class.java) shouldBe 1
            environment.getProperty("spring.jpa.open-in-view",Boolean::class.java) shouldBe false
            context.containsBean("openEntityManagerInViewInterceptor") shouldBe false
            context.getBeansOfType(WebRequestInterceptor::class.java).values.none {
                it.javaClass.name.contains("OpenEntityManagerInView")
            } shouldBe true
            val marker=UUID.randomUUID().toString()
            val login="single-http-$marker"
            val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id",Long::class.java,login)!!
            val generation=jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'HTTP 단일 연결','2391-01-01','2391-06-30') RETURNING id",Long::class.java,710000+staff.toInt())!!
            val now=Timestamp.from(Instant.now())
            val text="  일반 TEXT\npost-image://단순문자  "
            val types=listOf("SESSION","OPERATION","ASSIGNMENT")
            val ids=types.associateWith { type ->
                val id=jdbc.queryForObject("INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at) VALUES (?,?,?,?,?,'조회 공지',?,?,?,?) RETURNING id",Long::class.java,
                    generation,staff,type,if(type=="ASSIGNMENT")"POSITIONS" else "GROUP",if(type=="ASSIGNMENT")null else "PLAYER",text,now,now,now)!!
                if(type=="ASSIGNMENT") {
                    jdbc.update("INSERT INTO assignment_post_details(post_id,generation_id,deadline_date,submission_url,submission_link_text) VALUES (?,?,'2391-05-01','https://example.test/submit','제출')",id,generation)
                    listOf("WEB","MOBILE").forEach { jdbc.update("INSERT INTO post_audience_positions(post_id,position) VALUES (?,?)",id,it) }
                }
                id
            }
            try {
                val token=staffAuth.login(StaffLoginCommand(login,"test-password")).accessToken
                val path="/api/admin/generations/$generation/posts"
                val images=(1..2).map { index ->
                    val response=mvc.perform(post("/api/admin/generations/$generation/post-images/presign")
                        .header("Authorization","Bearer $token").contentType("application/json")
                        .content(mapper.writeValueAsString(mapOf("filename" to "$index.jpg","contentType" to "image/jpeg","sizeBytes" to 3,"checksumSha256" to ("A".repeat(43)+"=")))))
                        .andExpect(status().isOk).andReturn().response.contentAsString
                    mapper.readTree(response).path("imageKey").asText()
                }
                val session=ids.getValue("SESSION")
                images.reversed().forEachIndexed { order,key ->
                    jdbc.update("INSERT INTO post_images(post_id,storage_key,original_filename,content_type,size_bytes,display_order) VALUES (?,?,'photo.jpg','image/jpeg',3,?)",session,key,order)
                    jdbc.update("UPDATE post_image_uploads SET status='ATTACHED',attached_post_id=?,cleanup_after=NULL,verified_content_type=expected_content_type,verified_size_bytes=expected_size_bytes,verified_checksum_sha256=expected_checksum_sha256 WHERE storage_key=?",session,key)
                }
                listOf(null,"ALL","SESSION","ASSIGNMENT","OPERATION").forEach { type ->
                    val request=get(path).header("Authorization","Bearer $token")
                    if(type!=null) request.param("type",type)
                    val response=mvc.perform(request).andExpect(status().isOk).andReturn().response.contentAsString
                    val items=mapper.readTree(response).path("items").iterator().asSequence().toList()
                    items.map { it.path("type").asText() } shouldBe if(type==null||type=="ALL")types.reversed()else listOf(type)
                    mapper.readTree(response).path("totalPostCount").asInt() shouldBe if(type==null||type=="ALL")3 else 1
                    items.firstOrNull { it.path("type").asText()=="ASSIGNMENT" }?.let { item ->
                        item.path("audience").path("positions").iterator().asSequence().map { it.asText() }.toSet() shouldBe setOf("WEB","MOBILE")
                    }
                }
                types.forEach { type ->
                    val id=ids.getValue(type)
                    val detail=mvc.perform(get("$path/$id").header("Authorization","Bearer $token"))
                        .andExpect(status().isOk).andExpect(jsonPath("$.contentMarkdown").value(text)).andReturn().response.contentAsString
                    val expected=if(type=="SESSION")images.reversed()else emptyList()
                    mapper.readTree(detail).path("images").iterator().asSequence().map { it.path("imageKey").asText() }.toList() shouldBe expected
                    val modified="수정 원문\n$type"
                    val response=mvc.perform(patch("$path/$id").header("Authorization","Bearer $token").contentType("application/json")
                        .content(mapper.writeValueAsString(mapOf("title" to "수정 제목","contentMarkdown" to modified,"imageKeys" to expected))))
                        .andExpect(status().isOk).andExpect(jsonPath("$.type").value(type)).andExpect(jsonPath("$.contentMarkdown").value(modified)).andReturn().response.contentAsString
                    if(type=="ASSIGNMENT") {
                        mapper.readTree(response).path("assignment").path("submissionUrl").asText() shouldBe "https://example.test/submit"
                    }
                    mapper.readTree(response).path("images").iterator().asSequence().map { it.path("imageKey").asText() }.toList() shouldBe expected
                }
                mvc.perform(get(path)).andExpect(status().isUnauthorized)
                mvc.perform(get("$path/${Long.MAX_VALUE}").header("Authorization","Bearer $token"))
                    .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                mvc.perform(patch("$path/${Long.MAX_VALUE}").header("Authorization","Bearer $token").contentType("application/json")
                    .content("""{"title":"없음","contentMarkdown":"본문","imageKeys":[]}"""))
                    .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("POST_NOT_FOUND"))
                val operation=ids.getValue("OPERATION")
                mvc.perform(patch("$path/$operation").header("Authorization","Bearer $token").contentType("application/json")
                    .content("""{"title":" ","contentMarkdown":"본문","imageKeys":[]}"""))
                    .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_POST_REQUEST"))
                // 실제 쓰기 트랜잭션 실패 뒤에도 다음 요청이 유일한 연결을 다시 사용할 수 있어야 한다.
                val constraint="ck_single_pool_patch_$staff"
                try {
                    jdbc.execute("ALTER TABLE posts ADD CONSTRAINT $constraint CHECK (title <> '합성 저장 실패')")
                    shouldThrow<jakarta.servlet.ServletException> {
                        mvc.perform(patch("$path/$operation").header("Authorization","Bearer $token").contentType("application/json")
                            .content("""{"title":"합성 저장 실패","contentMarkdown":"본문","imageKeys":[]}"""))
                    }
                    mvc.perform(get("$path/$operation").header("Authorization","Bearer $token")).andExpect(status().isOk)
                    mvc.perform(patch("$path/$operation").header("Authorization","Bearer $token").contentType("application/json")
                        .content("""{"title":"정상 재요청","contentMarkdown":"일반 본문","imageKeys":[]}"""))
                        .andExpect(status().isOk).andExpect(jsonPath("$.title").value("정상 재요청"))
                    mvc.perform(get(path).header("Authorization","Bearer $token")).andExpect(status().isOk)
                } finally { jdbc.execute("ALTER TABLE posts DROP CONSTRAINT IF EXISTS $constraint") }

            } finally {
                val selector="SELECT id FROM posts WHERE generation_id=$generation"
                jdbc.update("DELETE FROM post_image_uploads WHERE generation_id=?",generation)
                listOf("post_images","post_audience_positions","assignment_post_details").forEach { jdbc.update("DELETE FROM $it WHERE post_id IN ($selector)") }
                jdbc.update("DELETE FROM posts WHERE generation_id=?",generation)
                jdbc.update("DELETE FROM staff_sessions WHERE staff_id=?",staff)
                jdbc.update("DELETE FROM staff WHERE id=?",staff)
                jdbc.update("DELETE FROM generations WHERE id=?",generation)
            }
        }
    }
})
