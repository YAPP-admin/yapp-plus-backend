package backend.yappplus.auth.oidc

import backend.yappplus.auth.application.OidcAuthenticationException
import backend.yappplus.user.OidcProvider
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

internal fun interface OidcJwksFetcher {
    fun fetch(provider: OidcProvider): String
}

@Component
internal class HttpOidcJwksFetcher : OidcJwksFetcher {
    private val httpClient = HttpClient.newHttpClient()

    override fun fetch(provider: OidcProvider): String {
        val url = when (provider) {
            OidcProvider.KAKAO -> "https://kauth.kakao.com/.well-known/jwks.json"
            OidcProvider.APPLE -> "https://appleid.apple.com/auth/keys"
            OidcProvider.GOOGLE -> "https://www.googleapis.com/oauth2/v3/certs"
        }
        val response = try {
            httpClient.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        } catch (exception: Exception) {
            throw OidcAuthenticationException("OIDC provider request failed.", exception)
        }
        if (response.statusCode() !in 200..299) throw OidcAuthenticationException("OIDC provider key request failed.")
        return response.body()
    }
}
