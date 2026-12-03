package xyz.sam1112220.silvra.core

/** Fixed values shared by every Silvra app (PROJECT_SPEC.md, PROTOCOL.md). */
object Silvra {
    const val DEVELOPER = "Sam (Sam1112220)"
    const val BLOG_URL = "https://blog.sam1112220.xyz"
    const val BILIBILI_URL = "https://b23.tv/TxObfuq"
    const val BILIBILI_LABEL = "Sam1112220的个人空间 - 哔哩哔哩"

    /** Unified library config file in the root of each movie folder (PROTOCOL.md §1). */
    const val CONFIG_FILE = "silvra-library.json"
    const val CONFIG_FORMAT = "silvra-library"
    const val CONFIG_SCHEMA_VERSION = 1
    const val CONFIG_READER_VERSION = 1
    const val CONFIG_MAX_BYTES = 16 * 1024 * 1024

    /** Remote control (PROTOCOL.md §2). */
    const val REMOTE_SERVICE_TYPE = "_silvra-remote._tcp"
    const val REMOTE_DEFAULT_PORT = 47800
    const val REMOTE_PORT_TRIES = 10
    const val REMOTE_HTTP_PATH = "/jsonrpc"
    const val REMOTE_WS_PATH = "/jsonrpc/ws"
    const val PROTOCOL_VERSION = 1
}
