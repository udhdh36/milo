package com.nexusai.app

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppIconDarkModeAndScaleTest {

    private fun resFile(relative: String): File {
        val candidates = listOf(
            File("src/main/res/$relative"),
            File("app/src/main/res/$relative"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Android resource not found: $relative (cwd=${File(".").absolutePath})")
    }

    @Test
    fun adaptiveLauncherIconsDeclareBackgroundForegroundAndMonochrome() {
        for (name in listOf("mipmap-anydpi-v26/ic_launcher.xml", "mipmap-anydpi-v26/ic_launcher_round.xml")) {
            val xml = resFile(name).readText()
            assertTrue("$name must reference ic_launcher_background", xml.contains("@drawable/ic_launcher_background"))
            assertTrue("$name must reference ic_launcher_foreground", xml.contains("@drawable/ic_launcher_foreground"))
            assertTrue("$name must declare monochrome layer for themed/dark icons", xml.contains("@drawable/ic_launcher_monochrome"))
        }
    }

    @Test
    fun darkModeLauncherBackgroundAndForegroundExistAndInvertPalette() {
        val lightBg = resFile("drawable/ic_launcher_background.xml").readText()
        val darkBg = resFile("drawable-night/ic_launcher_background.xml").readText()
        assertNotEquals("Night launcher background must differ from light background", lightBg, darkBg)
        assertTrue("Light background must use porcelain palette", lightBg.contains("#FFFBFCFE"))
        assertTrue("Dark background must use obsidian palette", darkBg.contains("#FF22242E") && darkBg.contains("#FF111218"))

        val lightFg = resFile("drawable/ic_launcher_foreground.xml").readText()
        val darkFg = resFile("drawable-night/ic_launcher_foreground.xml").readText()
        assertNotEquals("Night launcher foreground must differ from light foreground", lightFg, darkFg)
        assertTrue("Light foreground eyes must be white", lightFg.contains("#FFFFFFFF"))
        assertTrue("Dark foreground body must be porcelain", darkFg.contains("#FFEDEFF5"))
        assertTrue("Dark foreground eyes must be obsidian", darkFg.contains("#FF15171E"))
    }

    @Test
    fun enlargedCenterPatternScaleMatchesAcrossLightDarkAndMonochrome() {
        val scaleRegex = Regex("""android:scaleX="([0-9.]+)"""")
        for (path in listOf(
            "drawable/ic_launcher_foreground.xml",
            "drawable-night/ic_launcher_foreground.xml",
            "drawable/ic_launcher_monochrome.xml",
        )) {
            val xml = resFile(path).readText()
            val match = scaleRegex.find(xml)
            assertTrue("$path must declare scaleX", match != null)
            val scale = match!!.groupValues[1].toDouble()
            assertTrue("$path scale ($scale) must be enlarged above original 0.66", scale >= 0.72)
            assertTrue("$path scale ($scale) must stay within safe adaptive bounds (<= 0.75)", scale <= 0.75)
        }

        val mono = resFile("drawable/ic_launcher_monochrome.xml").readText()
        assertTrue("Monochrome vector must use nonZero fillType for CW body + CCW eye cutouts", mono.contains("""android:fillType="nonZero""""))
        assertTrue("Monochrome vector must cut out twin capsule eyes CCW", mono.contains("A3.8,3.8 0 0,0 36.95,44.55") && mono.contains("A3.8,3.8 0 0,0 55.45,44.55"))
    }
}
