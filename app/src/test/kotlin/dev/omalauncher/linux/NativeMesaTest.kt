package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class NativeMesaTest {
    private fun parses(script: String): Boolean {
        val shell = ProcessBuilder("bash", "-n", "-c", script).redirectErrorStream(true).start()
        val out = shell.inputStream.bufferedReader().readText()
        assertTrue(shell.waitFor(10, TimeUnit.SECONDS))
        return (shell.exitValue() == 0).also { if (!it) println(out) }
    }

    @Test fun theScriptsParse() = assertTrue(parses(NativeMesa.installScript()) && parses(NativeMesa.PROBE))

    @Test fun theOldMesaGoesOnlyOnceTheNewOneIsWhole() {
        val script = NativeMesa.installScript()
        assertTrue(script.indexOf("sha256sum -c") < script.indexOf("rm -rf ${NativeMesa.HOME} &&"))
        assertTrue(script.indexOf("archive.sha256") < script.indexOf("rm -rf ${NativeMesa.HOME} &&"))
    }

    @Test fun everyLibraryComesFromOneMesa() =
        assertEquals(emptyList<String>(), NativeMesa.env.filter { "/" in it && NativeMesa.HOME !in it })
}
