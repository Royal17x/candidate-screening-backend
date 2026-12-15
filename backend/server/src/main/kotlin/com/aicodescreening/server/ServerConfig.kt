package com.aicodescreening.server

import java.net.InetAddress
import java.net.UnknownHostException

internal const val DEFAULT_SESSION_REQUESTS_PER_HOUR = 60
data class ServerConfig(
    val host: String,
    val port: Int,
    val sessionRequestsPerHour: Int = DEFAULT_SESSION_REQUESTS_PER_HOUR,
    val trustLocalProxy: Boolean = false
) {
    init {
        require(host.isNotBlank()) {
            "SERVER_HOST не должен быть пустым"
        }
        require(port in 1..65535) {
            "SERVER_PORT должен быть в диапазоне от 1 до 65535"
        }
        require(sessionRequestsPerHour > 0) {
            "SESSION_REQUESTS_PER_HOUR должен быть больше нуля"
        }
        require(!trustLocalProxy || host == "127.0.0.1") {
            "SERVER_TRUST_LOCAL_PROXY требует SERVER_HOST=127.0.0.1"
        }
    }
}

fun loadServerConfig(
    environment: Map<String, String> = System.getenv()
): ServerConfig {
    val host = (environment["SERVER_HOST"] ?: "127.0.0.1").trim()
    val portText = environment["SERVER_PORT"] ?: "8080"

    val port = portText.toIntOrNull()
        ?: throw IllegalArgumentException(
            "SERVER_PORT должен быть целым числом"
        )

    val sessionRequestsPerHour = environment["SESSION_REQUESTS_PER_HOUR"]
        ?.let { value ->
            value.toIntOrNull()
                ?: throw IllegalArgumentException(
                    "SESSION_REQUESTS_PER_HOUR должен быть целым числом"
                )
        }
        ?: DEFAULT_SESSION_REQUESTS_PER_HOUR

    return ServerConfig(
        host = host,
        port = port,
        sessionRequestsPerHour = sessionRequestsPerHour,
        trustLocalProxy = environment["SERVER_TRUST_LOCAL_PROXY"]?.let {
            requireNotNull(it.toBooleanStrictOrNull()) { "SERVER_TRUST_LOCAL_PROXY должен быть true или false" }
        } ?: false
    )
}

private val ipv4Address = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")
private val ipv6Address = Regex("[0-9a-fA-F:.]{2,45}")

internal fun rateLimitAddress(remote: String, forwarded: String?, trustLocalProxy: Boolean): String {
    if (!trustLocalProxy || remote != "127.0.0.1" || forwarded == null) return remote
    if (!ipv4Address.matches(forwarded) && !(':' in forwarded && ipv6Address.matches(forwarded))) return remote

    return try {
        InetAddress.getByName(forwarded).hostAddress
    } catch (_: UnknownHostException) {
        remote
    }
}
