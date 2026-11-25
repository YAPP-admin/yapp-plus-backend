package backend.yappplus.post

import backend.yappplus.post.application.*
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import io.kotest.core.spec.style.BehaviorSpec
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.lang.reflect.Proxy
import java.time.Clock

internal class AdminPostQueryErrorMappingTest:BehaviorSpec({
    given("공지 조회 포트의 안전한 application 실패") {
        listOf(false,true).forEach { temporary ->
            then("목록·상세·수정의 ${if(temporary)503 else 500} 응답은 고정 문구이며 내부 정보를 노출하지 않는다") {
                val cause=IllegalStateException("민감한 합성 SQL과 호스트: jdbc:private-example")
                val failure=if(temporary)PostQueryUnavailableException(cause)else PostQueryFailedException(cause)
                val port=Proxy.newProxyInstance(AdminPostPort::class.java.classLoader,arrayOf(AdminPostPort::class.java)) { _,method,_ ->
                    when(method.name.substringBefore('-')) {
                        "generationExists" -> true
                        "findPostList","findPostDetail","findPost" -> throw failure
                        else -> error("호출하면 안 되는 포트 메서드 ${method.name}")
                    }
                } as AdminPostPort
                val storage=Proxy.newProxyInstance(PostImageStoragePort::class.java.classLoader,arrayOf(PostImageStoragePort::class.java)) { _,_,_ -> error("이미지 호출 금지") } as PostImageStoragePort
                val service=AdminPostService(port,storage,PostImageKeyGenerator { _,_->error("사용하지 않음") },Clock.systemUTC())
                val mvc=MockMvcBuilders.standaloneSetup(AdminPostController(service)).build()
                val path="/api/admin/generations/1/posts"
                val requests=listOf(get(path),get("$path/1"),patch("$path/1").requestAttr(STAFF_ID_ATTRIBUTE,1L).contentType("application/json")
                    .content("""{"title":"제목","contentMarkdown":"본문","imageKeys":[]}"""))
                requests.forEach { request ->
                    mvc.perform(request).andExpect(status().`is`(if(temporary)503 else 500))
                        .andExpect(jsonPath("$.code").value(if(temporary)"POST_QUERY_UNAVAILABLE" else "POST_QUERY_FAILED"))
                        .andExpect(jsonPath("$.message").value(if(temporary)"공지 조회를 일시적으로 처리할 수 없습니다." else "공지 조회 처리 중 오류가 발생했습니다."))
                        .andExpect(header().doesNotExist("Retry-After"))
                }
            }
        }
    }
})
