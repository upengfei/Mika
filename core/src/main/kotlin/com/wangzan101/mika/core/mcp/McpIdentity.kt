package com.wangzan101.mika.core.mcp

/** Public names for the MCP server. Dispatch keeps one canonical set of handlers. */
enum class McpIdentity(val id: String, val title: String) {
    Mika("mika", "Mika"),
    Shike("shike", "Shike");

    internal fun toolName(name: String): String =
        if (this == Shike && name.startsWith("mika_")) "shike_" + name.removePrefix("mika_") else name

    internal fun handlerName(name: String): String =
        if (this == Shike && name.startsWith("shike_")) "mika_" + name.removePrefix("shike_") else name

    internal fun wording(text: String): String =
        if (this == Shike) text.replace("Mika", title).replace("mika_", "shike_") else text
}
