// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun parsesNestedValues() {
        @Suppress("UNCHECKED_CAST")
        val v = Json.parse("""{"a": [1, -2.5e2, true, false, null], "b": {"c": "x\"y\u00e9\n"}, "d": []}""") as Map<String, Any?>
        assertEquals(listOf(1.0, -250.0, true, false, null), v.arr("a"))
        assertEquals("x\"yé\n", v.obj("b")!!.str("c"))
        assertEquals(emptyList<Any?>(), v.arr("d"))
    }

    @Test
    fun roundTrips() {
        val original = mapOf("id" to "a\"b", "n" to 3, "x" to 0.125, "list" to listOf(true, null, "é"), "empty" to emptyMap<String, Any>())
        val text = Json.write(original)
        assertEquals("""{"id":"a\"b","n":3,"x":0.125,"list":[true,null,"é"],"empty":{}}""", text)
        @Suppress("UNCHECKED_CAST")
        val back = Json.parse(text) as Map<String, Any?>
        assertEquals(0.125, back.num("x")!!, 0.0)
        assertEquals("a\"b", back.str("id"))
    }

    @Test
    fun rejectsBrokenJson() {
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "\"open", "nul", "1 2")) {
            assertTrue(bad, runCatching { Json.parse(bad) }.exceptionOrNull() is Json.JsonException)
        }
    }
}
