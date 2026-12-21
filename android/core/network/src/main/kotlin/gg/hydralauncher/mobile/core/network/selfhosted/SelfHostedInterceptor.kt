package gg.hydralauncher.mobile.core.network.selfhosted

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sends the save storage requests ([SelfHostedServer.featuresFor]) to the self-hosted server when
 * one is set up. Goes after the auth interceptor, so the request keeps the official token; a 401
 * from the server never refreshes or ends the official session, because the authenticator only
 * acts on the Hydra API's host.
 */
class SelfHostedInterceptor(
    private val server: SelfHostedServer,
    private val apiHost: String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != apiHost) return chain.proceed(request)
        val features = SelfHostedServer.featuresFor(request.url) ?: return chain.proceed(request)
        val base = server.baseFor(features) ?: return chain.proceed(request)
        return chain.proceed(request.newBuilder().url(SelfHostedServer.onServer(base, request.url)).build())
    }
}
