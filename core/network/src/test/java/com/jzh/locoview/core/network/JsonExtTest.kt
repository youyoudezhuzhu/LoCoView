package com.jzh.locoview.core.network

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JsonExtTest {

    @Test
    fun `JsonExt 对 JsonNull 返回 null 而非字面量 null`() {
        val obj = buildJsonObject {
            put("s", JsonNull)
            put("i", JsonNull)
            put("l", JsonNull)
            put("b", JsonNull)
            put("ok", JsonPrimitive("hello"))
            put("num", JsonPrimitive(42))
            put("flag", JsonPrimitive(true))
        }
        assertNull(obj.str("s"))
        assertNull(obj.int("i"))
        assertNull(obj.long("l"))
        assertNull(obj.bool("b"))
        assertEquals("hello", obj.str("ok"))
        assertEquals(42, obj.int("num"))
        assertEquals(true, obj.bool("flag"))
    }
}
