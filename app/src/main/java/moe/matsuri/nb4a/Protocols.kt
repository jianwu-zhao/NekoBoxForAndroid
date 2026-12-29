package moe.matsuri.nb4a

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_NEKO
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import moe.matsuri.nb4a.proxy.config.ConfigBean

// Settings for all protocols, built-in or plugin
object Protocols {

    // Deduplication

    class Deduplication(
        val bean: AbstractBean, val type: String
    ) {

        fun hash(): String {
            if (bean is ConfigBean) {
                return bean.config
            }
            return bean.serverAddress + bean.serverPort + type
        }

        override fun hashCode(): Int {
            return hash().toByteArray().contentHashCode()
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Deduplication

            return hash() == other.hash()
        }

    }

    // Display

    fun Context.getProtocolColor(type: Int): Int {
        return when (type) {
            TYPE_NEKO -> getColorAttr(android.R.attr.textColorPrimary)
            else -> getColorAttr(R.attr.accentOrTextSecondary)
        }
    }

    // Test

    fun genFriendlyMsg(msg: String): String {
        val msgL = msg.lowercase()
        return when {
            msgL.contains("unexpected http status") -> {
                val code = msg.substringAfterLast(':').trim().toIntOrNull() ?: 0
                app.getString(R.string.connection_test_error_status_code, code)
            }

            msgL.contains("timeout") || msgL.contains("deadline") -> {
                app.getString(R.string.connection_test_timeout_error)
            }

            msgL.contains("tls") || msgL.contains("handshake") || msgL.contains("certificate") -> {
                app.getString(R.string.connection_test_tls_error)
            }

            msgL.contains("no such host") || msgL.contains("dns") || msgL.contains("server misbehaving") || msgL.contains("name resolution") -> {
                app.getString(R.string.connection_test_dns_error)
            }

            msgL.contains("refused") || msgL.contains("closed pipe") || msgL.contains("reset by peer") -> {
                app.getString(R.string.connection_test_refused)
            }

            msgL.contains("unreachable") || msgL.contains("no route") -> {
                app.getString(R.string.connection_test_unreachable)
            }

            msgL.contains("unknown outbound") || msgL.contains("unmarshal") || msgL.contains("parse") ||
                msgL.contains("missing") || msgL.contains("invalid config") || msgL.contains("build config") -> {
                app.getString(R.string.connection_test_config_error)
            }

            else -> msg
        }
    }

}
