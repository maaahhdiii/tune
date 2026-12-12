package app.tune.music.data.session

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Rewrites Retrofit's placeholder base URL to the signed-in server and authenticates the request:
 * Navidrome (Subsonic API) gets token/salt query parameters; the Tune server (paths under sync/) gets a
 * bearer token in the Authorization header, renewed once if the server answers 401.
 */
class SubsonicInterceptor(private val sessions: SessionManager, private val tuneAuth: TuneAuth) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val session = sessions.active ?: throw IOException("Not signed in")
        val original = chain.request()
        val tune = TokenPolicy.isTuneServerPath(original.url.pathSegments)
        val url = session.serverUrl.toHttpUrl().newBuilder().apply {
            original.url.pathSegments.filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
            for (i in 0 until original.url.querySize) {
                addQueryParameter(original.url.queryParameterName(i), original.url.queryParameterValue(i))
            }
            if (!tune) session.authParams().forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val request = original.newBuilder().url(url).build()
        if (!tune) return chain.proceed(request)

        val token = tuneAuth.accessToken(session)
        val response = chain.proceed(request.bearer(token))
        if (response.code != 401) return response
        response.close()
        return chain.proceed(request.bearer(tuneAuth.afterUnauthorized(session, token)))
    }

    private fun Request.bearer(token: String) = newBuilder().header("Authorization", "Bearer $token").build()
}
