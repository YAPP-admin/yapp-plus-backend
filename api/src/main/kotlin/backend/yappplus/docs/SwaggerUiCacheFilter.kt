package backend.yappplus.docs

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.Collections
import java.util.Enumeration

@Component
internal class SwaggerUiCacheFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !request.requestURI.removePrefix(request.contextPath).startsWith("/swagger-ui/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        filterChain.doFilter(WithoutConditionalHeaders(request), response)
    }

    private class WithoutConditionalHeaders(request: HttpServletRequest) : HttpServletRequestWrapper(request) {
        override fun getHeader(name: String): String? =
            if (name.isConditionalHeader()) null else super.getHeader(name)

        override fun getHeaders(name: String): Enumeration<String> =
            if (name.isConditionalHeader()) Collections.emptyEnumeration() else super.getHeaders(name)

        override fun getDateHeader(name: String): Long =
            if (name.isConditionalHeader()) -1 else super.getDateHeader(name)

        override fun getHeaderNames(): Enumeration<String> =
            Collections.enumeration(Collections.list(super.getHeaderNames()).filterNot { it.isConditionalHeader() })

        private fun String.isConditionalHeader(): Boolean =
            equals(HttpHeaders.IF_MODIFIED_SINCE, ignoreCase = true) || equals(HttpHeaders.IF_NONE_MATCH, ignoreCase = true)
    }
}
