package com.yusufalper.airtouch

import org.junit.Assert.assertTrue
import org.junit.Test

class SnapTest {
    @Test fun snapScenarios() {
        val res = SnapScenarios.runAll()
        res.forEach { println(it) }
        val bad = res.filter { it.startsWith("HATA") }
        assertTrue("Basarisiz senaryolar:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
