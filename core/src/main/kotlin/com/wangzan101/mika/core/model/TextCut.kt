package com.wangzan101.mika.core.model

/**
 * 按 UTF-16 单元截到至多 [max] 个,不把一个字符切成两半:emoji 等增补字符是一对代理、占两个单元,切点落在中间时退一格。
 */
fun String.takeWhole(max: Int): String = substring(0, wholeEnd(0, max))

/** 从 [from] 起、至多 [max] 个单元的终点(不含);切点落在一对代理中间时退一格(见 [takeWhole])。 */
fun String.wholeEnd(from: Int, max: Int): Int {
    val end = from + max.coerceIn(0, (length - from).coerceAtLeast(0))
    return if (end > from && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end - 1 else end
}
