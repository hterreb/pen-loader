package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Test

class SmokeTest {
    @Test fun jsonIsAvailable() {
        assertEquals("x", org.json.JSONObject("{\"a\":\"x\"}").getString("a"))
    }
}
