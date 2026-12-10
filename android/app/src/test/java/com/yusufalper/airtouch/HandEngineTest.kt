package com.yusufalper.airtouch

import org.junit.Assert.assertTrue
import org.junit.Test

class HandEngineTest {
    @Test fun handScenarios() {
        val text = javaClass.classLoader!!.getResource("hand_frames.txt")!!.readText()
        val res = HandScenarios.runAll(HandScenarios.load(text))
        res.forEach { println(it) }
        val bad = res.filter { it.startsWith("HATA") }
        assertTrue("Basarisiz senaryolar:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
