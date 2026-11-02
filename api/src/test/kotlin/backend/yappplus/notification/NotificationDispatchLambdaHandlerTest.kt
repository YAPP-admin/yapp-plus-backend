package backend.yappplus.notification

import backend.yappplus.notification.application.DispatchSummary
import backend.yappplus.notification.application.NotificationService
import backend.yappplus.post.application.PostPushDispatchPort
import backend.yappplus.post.application.PostPushSenderPort
import backend.yappplus.post.application.PostPushService
import com.amazonaws.services.lambda.runtime.Context
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.assertions.throwables.shouldThrow
import org.mockito.Mockito
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Clock

internal class NotificationDispatchLambdaHandlerTest : BehaviorSpec({
    given("공지와 일반 알림이 같은 정기 호출에 대기하면") {
        then("공지 배치를 먼저 실행하고 일반 알림도 실행한다") {
            val order = mutableListOf<String>()
            val normal = Mockito.mock(NotificationService::class.java)
            Mockito.`when`(normal.dispatch(100)).thenAnswer {
                order += "일반"
                DispatchSummary(0, 0)
            }
            val posts = PostPushService(object : PostPushDispatchPort {
                override fun dispatchDue(
                    now: java.time.Instant,
                    limit: Int,
                    sender: PostPushSenderPort,
                    canStartCall: () -> Boolean,
                ): DispatchSummary {
                    order += "공지"
                    canStartCall() shouldBe true
                    return DispatchSummary(0, 0)
                }
            }, PostPushSenderPort { error("발송 대상 없음") }, Clock.systemUTC())
            val context = Mockito.mock(Context::class.java)
            Mockito.`when`(context.remainingTimeInMillis).thenReturn(180_000)
            val output = ByteArrayOutputStream()
            NotificationDispatchLambdaHandler(normal, true, posts)
                .handleRequest(ByteArrayInputStream(byteArrayOf()), output, context)
            order shouldBe listOf("공지", "일반")
        }
        then("남은 시간이 부족하면 새 배치를 시작하지 않는다") {
            val normal = Mockito.mock(NotificationService::class.java)
            val context = Mockito.mock(Context::class.java)
            Mockito.`when`(context.remainingTimeInMillis).thenReturn(50_000)
            NotificationDispatchLambdaHandler(normal, true)
                .handleRequest(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), context)
            Mockito.verifyNoInteractions(normal)
        }
        then("공지 예산 아래로 내려가면 일반 알림 예산을 먼저 보존한다") {
            val normal = Mockito.mock(NotificationService::class.java)
            Mockito.`when`(normal.dispatch(100)).thenReturn(DispatchSummary(0, 0))
            val posts = Mockito.mock(PostPushService::class.java)
            val context = Mockito.mock(Context::class.java)
            Mockito.`when`(context.remainingTimeInMillis).thenReturn(100_000)
            NotificationDispatchLambdaHandler(normal, true, posts)
                .handleRequest(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), context)
            Mockito.verifyNoInteractions(posts)
            Mockito.verify(normal).dispatch(100)
        }
        then("공지 배치가 실패해도 일반 배치를 실행하고 호출 실패를 노출한다") {
            val normal = Mockito.mock(NotificationService::class.java)
            Mockito.`when`(normal.dispatch(100)).thenReturn(DispatchSummary(0, 0))
            val posts = PostPushService(object : PostPushDispatchPort {
                override fun dispatchDue(now: java.time.Instant, limit: Int, sender: PostPushSenderPort,
                    canStartCall: () -> Boolean): DispatchSummary = throw IllegalStateException("공지 DB 장애")
            }, PostPushSenderPort { error("발송 대상 없음") }, Clock.systemUTC())
            val context = Mockito.mock(Context::class.java)
            Mockito.`when`(context.remainingTimeInMillis).thenReturn(180_000)
            shouldThrow<IllegalStateException> {
                NotificationDispatchLambdaHandler(normal, true, posts)
                    .handleRequest(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), context)
            }
            Mockito.verify(normal).dispatch(100)
        }
    }
})
