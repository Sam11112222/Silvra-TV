package xyz.sam1112220.silvra.core.vfs

import jcifs.smb.SmbException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

/** Why a library operation failed, precise enough for a message a person can act on. */
enum class ErrorKind {
    NOT_FOUND, RATE_LIMIT, FORBIDDEN, AUTH, EXISTS, NETWORK, HOST_NOT_FOUND, TIMEOUT,
    /** The SMB share name does not exist on the server. */
    BAD_SHARE,
    /** SMB protocol negotiation failed (dialect / signing / encryption mismatch). */
    DIALECT,
    /** The server refuses guest or anonymous access (or an empty password). */
    GUEST_DENIED,
    /** The account is disabled, locked or its password expired. */
    ACCOUNT,
    SERVER,
}

/** Classifies SMB (jcifs-ng), AList and network failures, following the cause chain. Never throws. */
object Errors {
    // NT status codes (MS-ERREF)
    private const val LOGON_FAILURE = 0xC000006D.toInt()
    private const val WRONG_PASSWORD = 0xC000006A.toInt()
    private const val NO_SUCH_USER = 0xC0000064.toInt()
    private const val ACCOUNT_RESTRICTION = 0xC000006E.toInt()
    private const val ACCOUNT_DISABLED = 0xC0000072.toInt()
    private const val ACCOUNT_LOCKED_OUT = 0xC0000234.toInt()
    private const val PASSWORD_EXPIRED = 0xC0000071.toInt()
    private const val PASSWORD_MUST_CHANGE = 0xC0000224.toInt()
    private const val ACCESS_DENIED = 0xC0000022.toInt()
    private const val WRITE_PROTECTED = 0xC00000A2.toInt()
    private const val BAD_NETWORK_NAME = 0xC00000CC.toInt()
    private const val OBJECT_NAME_NOT_FOUND = 0xC0000034.toInt()
    private const val OBJECT_PATH_NOT_FOUND = 0xC000003A.toInt()
    private const val OBJECT_NAME_INVALID = 0xC0000033.toInt()
    private const val NO_SUCH_FILE = 0xC000000F.toInt()
    private const val OBJECT_NAME_COLLISION = 0xC0000035.toInt()
    private const val NOT_SUPPORTED = 0xC00000BB.toInt()
    private const val INVALID_NETWORK_RESPONSE = 0xC00000C3.toInt()

    fun kindOf(t: Throwable): ErrorKind {
        try {
            var e: Throwable? = t
            var depth = 0
            while (e != null && depth++ < 8) {
                when (e) {
                    is AListException -> return when (e.kind) {
                        AListException.Kind.NOT_FOUND -> ErrorKind.NOT_FOUND
                        AListException.Kind.RATE_LIMIT -> ErrorKind.RATE_LIMIT
                        AListException.Kind.FORBIDDEN -> ErrorKind.FORBIDDEN
                        AListException.Kind.AUTH -> ErrorKind.AUTH
                        AListException.Kind.EXISTS -> ErrorKind.EXISTS
                        AListException.Kind.NETWORK -> kindOfCause(e.cause) ?: ErrorKind.NETWORK
                        else -> ErrorKind.SERVER
                    }
                    is SmbException -> statusKind(e.ntStatus)?.let { return it }
                    is UnknownHostException -> return ErrorKind.HOST_NOT_FOUND
                    is SocketTimeoutException -> return ErrorKind.TIMEOUT
                    is ConnectException, is NoRouteToHostException, is PortUnreachableException -> return ErrorKind.NETWORK
                    is EOFException -> return ErrorKind.DIALECT
                }
                e = e.cause
            }
            // Second pass: message text, only when no exception in the chain had a precise type or status.
            e = t
            depth = 0
            while (e != null && depth++ < 8) {
                val m = (e.message ?: "").lowercase(Locale.ROOT)
                when {
                    m.contains("connection reset") || m.contains("reset by peer") || m.contains("broken pipe") -> return ErrorKind.DIALECT
                    m.contains("negotiat") || m.contains("dialect") || m.contains("signature verification") ||
                        m.contains("unexpected message") || m.contains("protocol") && m.contains("smb") -> return ErrorKind.DIALECT
                    m.contains("logon failure") || m.contains("bad password") -> return ErrorKind.AUTH
                    m.contains("bad network name") -> return ErrorKind.BAD_SHARE
                    m.contains("timed out") || m.contains("timeout") -> return ErrorKind.TIMEOUT
                    m.contains("failed to connect") || m.contains("connection refused") || m.contains("network is unreachable") -> return ErrorKind.NETWORK
                }
                e = e.cause
            }
            if (t is InterruptedIOException) return ErrorKind.TIMEOUT
            if (t is SocketException) return ErrorKind.NETWORK
        } catch (ignored: Throwable) {
            // classification must never fail
        }
        return ErrorKind.SERVER
    }

    private fun kindOfCause(t: Throwable?): ErrorKind? = when (t) {
        null -> null
        is UnknownHostException -> ErrorKind.HOST_NOT_FOUND
        is SocketTimeoutException -> ErrorKind.TIMEOUT
        else -> null
    }

    private fun statusKind(s: Int): ErrorKind? = when (s) {
        LOGON_FAILURE, WRONG_PASSWORD, NO_SUCH_USER -> ErrorKind.AUTH
        ACCOUNT_RESTRICTION -> ErrorKind.GUEST_DENIED
        ACCOUNT_DISABLED, ACCOUNT_LOCKED_OUT, PASSWORD_EXPIRED, PASSWORD_MUST_CHANGE -> ErrorKind.ACCOUNT
        ACCESS_DENIED, WRITE_PROTECTED -> ErrorKind.FORBIDDEN
        BAD_NETWORK_NAME -> ErrorKind.BAD_SHARE
        OBJECT_NAME_NOT_FOUND, OBJECT_PATH_NOT_FOUND, OBJECT_NAME_INVALID, NO_SUCH_FILE -> ErrorKind.NOT_FOUND
        OBJECT_NAME_COLLISION -> ErrorKind.EXISTS
        NOT_SUPPORTED, INVALID_NETWORK_RESPONSE -> ErrorKind.DIALECT
        else -> null
    }

    /** Worth retrying with another SMB negotiation style or another anonymous login. */
    fun smbRetryable(t: Throwable, guest: Boolean): Boolean = when (kindOf(t)) {
        ErrorKind.DIALECT -> true
        ErrorKind.AUTH, ErrorKind.GUEST_DENIED, ErrorKind.FORBIDDEN -> guest
        else -> false
    }

    /** Short technical detail to show after the friendly sentence. */
    fun detail(t: Throwable): String {
        val s = t as? SmbException
        return when {
            s != null && s.ntStatus != 0 -> String.format(Locale.ROOT, "%s (0x%08X)", s.message ?: "SMB", s.ntStatus)
            else -> t.message ?: t.javaClass.simpleName
        }
    }
}
