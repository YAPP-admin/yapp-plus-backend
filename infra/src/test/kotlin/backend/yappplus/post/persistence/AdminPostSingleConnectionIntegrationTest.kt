package backend.yappplus.post.persistence

import backend.yappplus.testing.STAFF_TEST_PASSWORD_HASH
import backend.yappplus.post.AssignmentAudience
import backend.yappplus.post.GroupAudience
import backend.yappplus.post.PostCategoryCode
import backend.yappplus.post.application.*
import backend.yappplus.user.Position
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DelegatingDataSource
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLRecoverableException
import java.sql.SQLSyntaxErrorException
import java.sql.SQLTransientConnectionException
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@SpringBootTest(classes=[AdminPostPersistenceTestApplication::class],properties=[
    "spring.config.import=classpath:application-db.yml",
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.connection-timeout=1000",
])
@ApplyExtension(SpringExtension::class)
internal class AdminPostSingleConnectionIntegrationTest @Autowired constructor(
    private val jdbc: JdbcTemplate,
    private val dataSource: DataSource,
) : BehaviorSpec({
    fun measured(): Pair<AdminPostPersistenceAdapter,PostQueryRecordingDataSource> {
        val recorded=PostQueryRecordingDataSource(dataSource)
        return AdminPostPersistenceAdapter(JdbcTemplate(recorded)) to recorded
    }
    given("외부 트랜잭션 없이 연결 하나만 허용하는 공지 조회") {
        then("세 유형과 전체 목록의 순서·대상·읽음 수를 유지하고 그룹 목록은 직군 SQL을 실행하지 않는다") {
            (dataSource as HikariDataSource).maximumPoolSize shouldBe 1
            PostSinglePoolFixture(jdbc).use { f ->
                val session=f.post("SESSION");val operation=f.post("OPERATION");val assignment=f.post("ASSIGNMENT",setOf(Position.MOBILE,Position.SERVER))
                f.post("ASSIGNMENT",generation=f.otherGeneration)
                f.post("ASSIGNMENT",deleted=true)
                val (adapter,recorded)=measured()
                listOf("SESSION" to session,"OPERATION" to operation,"ASSIGNMENT" to assignment).forEach { (type,id) ->
                    recorded.sql.clear()
                    val row=adapter.findPostList(f.generation,PostCategoryCode(type),null,20).single()
                    row.postId shouldBe id
                    row.recipientCount shouldBe 1
                    row.readCount shouldBe 1
                    recorded.positionQueries() shouldBe if(type=="ASSIGNMENT")1 else 0
                    if(type=="ASSIGNMENT") (row.audience as AssignmentAudience).positions shouldBe setOf(Position.MOBILE,Position.SERVER)
                    else (row.audience as GroupAudience).target.name shouldBe "PLAYER"
                }
                recorded.sql.clear()
                adapter.findPostList(f.generation,null,null,20).map { it.postId } shouldBe listOf(assignment,operation,session)
                recorded.positionQueries() shouldBe 1
                adapter.findPostList(f.emptyGeneration,null,null,20) shouldBe emptyList()
            }
        }
        then("백 개와 lookahead를 포함한 실제 페이지 전체 직군을 한 번에 조회한다") {
            PostSinglePoolFixture(jdbc).use { f ->
                val expected=(0..100).map { index ->
                    f.post(if(index%2==0)"ASSIGNMENT" else "SESSION",if(index%4==0)setOf(Position.PM,Position.SERVER)else setOf(Position.WEB))
                }
                val (adapter,recorded)=measured()
                val rows=adapter.findPostList(f.generation,null,null,100)
                rows.map { it.postId } shouldBe expected.reversed().take(100)
                recorded.positionQueries() shouldBe 1
                rows.filter { it.categoryCode==PostCategoryCode.ASSIGNMENT }.forEach { row ->
                    val index=expected.indexOf(row.postId)
                    (row.audience as AssignmentAudience).positions shouldBe if(index%4==0)setOf(Position.PM,Position.SERVER)else setOf(Position.WEB)
                }
                recorded.sql.clear()
                val service=AdminPostService(adapter,UnusedSinglePoolStorage,PostImageKeyGenerator { _,_->error("사용하지 않음") },Clock.systemUTC())
                val page=service.findList(f.generation,null,null,100)
                page.items.size shouldBe 100
                (page.nextCursor!=null) shouldBe true
                recorded.positionQueries() shouldBe 1
                val last=service.findList(f.generation,null,page.nextCursor,100)
                last.items.map { it.postId } shouldBe listOf(expected.first())
                last.nextCursor shouldBe null
            }
        }
        then("세 유형 상세와 수정 전 복원은 본문·복수 직군·이미지 순서를 보존한다") {
            PostSinglePoolFixture(jdbc).use { f ->
                listOf("SESSION","OPERATION","ASSIGNMENT").forEach { type ->
                    val id=f.post(type,setOf(Position.IOS,Position.ANDROID))
                    f.image(id,"second",1);f.image(id,"first",0)
                    val (adapter,_)=measured()
                    val post=adapter.findPost(f.generation,id)!!
                    post.contentMarkdown shouldBe f.content
                    post.images.map { it.storageKey } shouldBe listOf("$id-first","$id-second")
                    val detail=adapter.findPostDetail(f.generation,id)!!
                    detail.post shouldBe post
                    detail.recipientCount shouldBe 1
                    detail.readCount shouldBe 1
                    if(type=="ASSIGNMENT") (post.audience as AssignmentAudience).positions shouldBe setOf(Position.IOS,Position.ANDROID)
                }
                val empty=f.post("SESSION")
                measured().first.findPost(f.generation,empty)!!.images shouldBe emptyList()
            }
        }
        then("없는 글과 다른 기수의 글은 기본 조회 뒤 후속 직군·이미지 SQL 없이 null이다") {
            PostSinglePoolFixture(jdbc).use { f ->
                val foreign=f.post("ASSIGNMENT",generation=f.otherGeneration)
                val (adapter,recorded)=measured()
                listOf(Long.MAX_VALUE,foreign).forEach { id ->
                    recorded.sql.clear()
                    adapter.findPost(f.generation,id) shouldBe null
                    recorded.sql.size shouldBe 1
                    recorded.sql.clear()
                    adapter.findPostDetail(f.generation,id) shouldBe null
                    recorded.sql.size shouldBe 1
                }
            }
        }
        then("세 read entry는 일시·복구 가능 오류와 일반 DB 오류를 application 오류로 분리한다") {
            val entries=listOf<(AdminPostPersistenceAdapter)->Any?>(
                { it.findPostList(1,null,null,20) },{ it.findPost(1,1) },{ it.findPostDetail(1,1) })
            entries.forEach { read ->
                listOf(SQLTransientConnectionException("합성 내부 연결 정보","08006"),SQLRecoverableException("합성 복구 오류")).forEach { fault ->
                    val adapter=AdminPostPersistenceAdapter(JdbcTemplate(PostQueryRecordingDataSource(dataSource,fault)))
                    val error=shouldThrow<PostQueryUnavailableException> { read(adapter) }
                    (error.cause is org.springframework.dao.DataAccessException) shouldBe true
                }
                val adapter=AdminPostPersistenceAdapter(JdbcTemplate(PostQueryRecordingDataSource(dataSource,SQLSyntaxErrorException("합성 비공개 SQL","42000"))))
                (shouldThrow<PostQueryFailedException> { read(adapter) }.cause is org.springframework.dao.DataAccessException) shouldBe true
            }
            (dataSource as HikariDataSource).hikariPoolMXBean.activeConnections shouldBe 0
        }
        then("직군 누락이라는 도메인 오류는 DB 조회 실패로 잘못 변환하지 않는다") {
            PostSinglePoolFixture(jdbc).use { f ->
                val id=f.post("ASSIGNMENT")
                jdbc.update("DELETE FROM post_audience_positions WHERE post_id=?",id)
                val adapter=measured().first
                shouldThrow<IllegalArgumentException> { adapter.findPostList(f.generation,null,null,20) }
                shouldThrow<IllegalArgumentException> { adapter.findPost(f.generation,id) }
                shouldThrow<IllegalArgumentException> { adapter.findPostDetail(f.generation,id) }
            }
        }
    }
})

private class PostQueryRecordingDataSource(delegate:DataSource,private val fault:SQLException?=null):DelegatingDataSource(delegate) {
    val sql=mutableListOf<String>()
    fun positionQueries()=sql.count { it.lowercase().contains("from post_audience_positions") }
    override fun getConnection():Connection=record(super.getConnection())
    override fun getConnection(username:String,password:String):Connection=record(super.getConnection(username,password))
    private fun record(connection:Connection):Connection=Proxy.newProxyInstance(Connection::class.java.classLoader,arrayOf(Connection::class.java)) { _,method,args ->
        if(method.name=="prepareStatement") {
            sql+=args!![0] as String
            fault?.let { throw it }
        }
        try { method.invoke(connection,*(args?:emptyArray())) } catch(error:InvocationTargetException) { throw error.targetException }
    } as Connection
}

private class PostSinglePoolFixture(private val jdbc:JdbcTemplate):AutoCloseable {
    private val marker=UUID.randomUUID().toString()
    val now:Instant=Instant.parse("2026-11-26T00:00:00Z")
    val content="  일반 본문\npost-image://단순문자  "
    val staff=jdbc.queryForObject("INSERT INTO staff(login_id,password_hash) VALUES (?,'$STAFF_TEST_PASSWORD_HASH') RETURNING id",Long::class.java,"single-post-$marker")!!
    val generation=gen(610000+staff.toInt()*3)
    val otherGeneration=gen(610001+staff.toInt()*3)
    val emptyGeneration=gen(610002+staff.toInt()*3)
    private val user=jdbc.queryForObject("INSERT INTO users(name,phone_number,oidc_provider,oidc_subject) VALUES ('단일 풀 독자',?,'GOOGLE',?) RETURNING id",Long::class.java,"+8210"+(10000000+staff%89999999),"single-post-$marker")!!
    init { jdbc.update("INSERT INTO members(user_id,review_status,review_source,role,reviewed_at) VALUES (?,'APPROVED','AUTOMATIC','PLAYER',now())",user) }
    private fun gen(number:Int):Long {
        val year=2390+number-610000
        return jdbc.queryForObject("INSERT INTO generations(number,name,activity_started_at,activity_ended_at) VALUES (?,'단일 연결 검증',?,?) RETURNING id",Long::class.java,
            number,java.time.LocalDate.of(year,1,1),java.time.LocalDate.of(year,6,30))!!
    }
    fun post(type:String,positions:Set<Position> = setOf(Position.SERVER),generation:Long=this.generation,deleted:Boolean=false):Long {
        val id=jdbc.queryForObject("INSERT INTO posts(generation_id,author_staff_id,category_code,audience_kind,audience_group,title,content_markdown,published_at,created_at,updated_at,deleted_at,deleted_by_staff_id) VALUES (?,?,?,?,?,'검증 공지',?,?,?,?,?,?) RETURNING id",Long::class.java,
            generation,staff,type,if(type=="ASSIGNMENT")"POSITIONS" else "GROUP",if(type=="ASSIGNMENT")null else "PLAYER",content,
            Timestamp.from(now),Timestamp.from(now),Timestamp.from(now),if(deleted)Timestamp.from(now.plusSeconds(1))else null,if(deleted)staff else null)!!
        if(type=="ASSIGNMENT") {
            jdbc.update("INSERT INTO assignment_post_details(post_id,generation_id,deadline_date,submission_url,submission_link_text) VALUES (?,?,'2390-05-01','https://example.test/submit','제출')",id,generation)
            positions.forEach { jdbc.update("INSERT INTO post_audience_positions(post_id,position) VALUES (?,?)",id,it.name) }
        }
        jdbc.update("INSERT INTO post_recipients(post_id,user_id,name_at_publish) VALUES (?,?,'단일 풀 독자')",id,user)
        jdbc.update("INSERT INTO post_acknowledgements(post_id,user_id,acknowledged_at) VALUES (?,?,?)",id,user,Timestamp.from(now))
        return id
    }
    fun image(post:Long,suffix:String,order:Int) { jdbc.update("INSERT INTO post_images(post_id,storage_key,original_filename,content_type,size_bytes,display_order) VALUES (?,?,'photo.jpg','image/jpeg',3,?)",post,"$post-$suffix",order) }
    override fun close() {
        val ids="SELECT id FROM posts WHERE author_staff_id=$staff"
        listOf("post_acknowledgements","post_recipients","post_audience_positions","assignment_post_details","post_images").forEach { jdbc.update("DELETE FROM $it WHERE post_id IN ($ids)") }
        jdbc.update("DELETE FROM posts WHERE author_staff_id=?",staff)
        jdbc.update("DELETE FROM members WHERE user_id=?",user);jdbc.update("DELETE FROM users WHERE id=?",user)
        jdbc.update("DELETE FROM generations WHERE id IN (?,?,?)",generation,otherGeneration,emptyGeneration)
        jdbc.update("DELETE FROM staff WHERE id=?",staff)
    }
}
private object UnusedSinglePoolStorage:PostImageStoragePort {
    override fun presignPut(imageKey:String,contentType:String,checksumSha256:String,ttl:Duration):PresignedPostImageUpload=error("사용하지 않음")
    override fun inspect(imageKey:String):InspectedPostImage=error("사용하지 않음")
    override fun readPrefix(imageKey:String,maximumBytes:Int):ByteArray=error("사용하지 않음")
    override fun presignGet(imageKey:String,ttl:Duration):PresignedPostImageDownload=error("사용하지 않음")
    override fun delete(imageKey:String)=Unit
}
