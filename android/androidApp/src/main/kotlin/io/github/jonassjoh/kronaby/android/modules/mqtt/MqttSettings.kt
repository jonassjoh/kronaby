package io.github.jonassjoh.kronaby.android.modules.mqtt

import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.actions.MAX_REQUEST_BODY_CHARACTERS
import io.github.jonassjoh.kronaby.core.actions.RequestFeedback
import io.github.jonassjoh.kronaby.core.mqtt.MqttPackets
import io.github.jonassjoh.kronaby.core.mqtt.MqttQos
import java.security.SecureRandom

/** The first invalid field, used for the Save-time toast. */
enum class MqttProblem { HOST, PORT, TOPIC, PAYLOAD, CLIENT_ID, USERNAME, PASSWORD }

data class MqttRequest(
    val host: String = "",
    val port: Int = MqttPackets.DEFAULT_PORT,
    val tls: Boolean = false,
    val username: String = "",
    val password: String = "",
    val clientId: String = "",
    val topic: String = "",
    val payload: String = "",
    val qos: MqttQos = MqttQos.AT_MOST_ONCE,
    val retain: Boolean = false,
    val feedback: RequestFeedback = RequestFeedback(),
) {
    val problem: MqttProblem? get() = when {
        host.isEmpty() || host.any { it.isWhitespace() || it in "/@?#" } -> MqttProblem.HOST

        port !in 1..MAX_PORT -> MqttProblem.PORT

        !MqttPackets.validTopic(topic) -> MqttProblem.TOPIC

        payload.length > MAX_REQUEST_BODY_CHARACTERS -> MqttProblem.PAYLOAD

        !MqttPackets.validString(clientId) -> MqttProblem.CLIENT_ID

        !MqttPackets.validString(username) -> MqttProblem.USERNAME

        // MQTT 3.1.1 only allows a password together with a username.
        !MqttPackets.validString(password) || (password.isNotEmpty() && username.isEmpty()) -> MqttProblem.PASSWORD

        else -> null
    }
    val valid: Boolean get() = problem == null

    /** Switching TLS moves a default port along with it; a custom port is kept. */
    fun withTls(enabled: Boolean): MqttRequest = copy(
        tls = enabled,
        port = when (port) {
            MqttPackets.DEFAULT_PORT, MqttPackets.DEFAULT_TLS_PORT ->
                if (enabled) MqttPackets.DEFAULT_TLS_PORT else MqttPackets.DEFAULT_PORT

            else -> port
        },
    )

    override fun toString(): String = "MqttRequest(<redacted>)"

    companion object {
        const val MAX_PORT = 65_535
    }
}

data class MqttSettings(val request: MqttRequest = MqttRequest()) {
    fun configuration(namespace: String = NAMESPACE) = ModuleConfiguration { writer ->
        val prefix = "$namespace.default"
        writer.string("$prefix.host", request.host)
        writer.integer("$prefix.port", request.port)
        writer.boolean("$prefix.tls", request.tls)
        writer.string("$prefix.username", request.username)
        writer.string("$prefix.password", request.password)
        writer.string("$prefix.client", request.clientId)
        writer.string("$prefix.topic", request.topic)
        writer.string("$prefix.payload", request.payload)
        writer.integer("$prefix.qos", request.qos.level)
        writer.boolean("$prefix.retain", request.retain)
        writer.integer("$prefix.start", request.feedback.start)
        writer.integer("$prefix.success", request.feedback.success)
        writer.integer("$prefix.error", request.feedback.error)
    }

    override fun toString(): String = "MqttSettings(<redacted>)"

    companion object {
        const val NAMESPACE = "mqtt"

        /** A missing client ID gets a new random one, kept from the next Save on; a saved empty ID stays empty. */
        fun load(store: ModulePreferences?, namespace: String = NAMESPACE): MqttSettings {
            val prefix = "$namespace.default"
            return MqttSettings(
                MqttRequest(
                    host = store?.string("$prefix.host").orEmpty(),
                    port = store?.integer("$prefix.port", MqttPackets.DEFAULT_PORT) ?: MqttPackets.DEFAULT_PORT,
                    tls = store?.boolean("$prefix.tls", false) ?: false,
                    username = store?.string("$prefix.username").orEmpty(),
                    password = store?.string("$prefix.password").orEmpty(),
                    clientId = store?.string("$prefix.client", MISSING).takeUnless { it == MISSING }
                        ?: generateClientId(),
                    topic = store?.string("$prefix.topic").orEmpty(),
                    payload = store?.string("$prefix.payload").orEmpty(),
                    qos = MqttQos.fromLevel(store?.integer("$prefix.qos") ?: 0),
                    retain = store?.boolean("$prefix.retain", false) ?: false,
                    feedback = RequestFeedback(
                        store?.integer("$prefix.start")?.coerceIn(0, 5) ?: 0,
                        store?.integer("$prefix.success")?.coerceIn(0, 5) ?: 0,
                        store?.integer("$prefix.error")?.coerceIn(0, 5) ?: 0,
                    ),
                ),
            )
        }

        /**
         * 20 characters, within the 23 every MQTT 3.1.1 broker must accept. Brokers are only required to accept
         * letters and digits; the hyphen is accepted by common brokers such as Mosquitto.
         */
        fun generateClientId(random: SecureRandom = SecureRandom()): String =
            CLIENT_ID_PREFIX + (1..CLIENT_ID_RANDOM_LENGTH).map { HEX[random.nextInt(HEX.length)] }.joinToString("")

        const val CLIENT_ID_PREFIX = "kronaby-"
        private const val CLIENT_ID_RANDOM_LENGTH = 12
        private const val HEX = "0123456789abcdef"
        private const val MISSING = "\u0000"
    }
}
