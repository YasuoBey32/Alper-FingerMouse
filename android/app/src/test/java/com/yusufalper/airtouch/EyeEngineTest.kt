package com.yusufalper.airtouch

import org.junit.Assert.assertTrue
import org.junit.Test

class EyeEngineTest {
    @Test fun eyeScenarios() {
        val text = javaClass.classLoader!!.getResource("eye_frames.txt")!!.readText()
        val res = EyeScenarios.runAll(EyeScenarios.load(text))
        res.forEach { println(it) }
        val bad = res.filter { it.startsWith("HATA") }
        assertTrue("Basarisiz senaryolar:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
