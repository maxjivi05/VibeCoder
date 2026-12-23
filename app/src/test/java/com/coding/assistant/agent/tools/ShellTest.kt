package com.coding.assistant.agent.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShellTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var shell: SimpleShell
    private lateinit var home: File

    @Before
    fun setUp() {
        home = tmp.newFolder("home")
        shell = SimpleShell(home, tmp.newFolder("state"), "/bin/sh")
    }

    private fun run(command: String, timeout: Long = 20) = runBlocking { shell.execute(command, timeout) }

    @Test
    fun `exit code and both streams are captured`() {
        val result = run("echo out; echo err >&2; exit 3")
        assertEquals(3, result.exitCode)
        assertTrue("out" in result.output && "err" in result.output)
    }

    @Test
    fun `cd carries over to the next command`() {
        File(home, "a b").mkdirs()
        run("cd 'a b' && true")
        assertEquals(File(home, "a b").canonicalPath, run("pwd").output.trim())
    }

    @Test
    fun `quoted separators do not split a command`() {
        assertEquals(1, ShellSyntax.split("echo 'a && b; c'").size)
        assertEquals(listOf("git", "commit", "-m", "a b"), ShellSyntax.words("git commit -m \"a b\""))
    }

    @Test
    fun `timeout ends the command`() {
        val started = System.currentTimeMillis()
        assertTrue(run("sleep 30", 1).exitCode != 0)
        assertTrue(System.currentTimeMillis() - started < 10_000)
    }

    @Test
    fun `cancelling stops the process`() = runBlocking {
        val marker = File(home, "late")
        val job = launch(Dispatchers.IO) {
            try { shell.execute("sleep 2; touch late", 20) } catch (e: CancellationException) { throw e }
        }
        delay(500)
        job.cancelAndJoin()
        delay(2500)
        assertFalse(marker.exists())
    }

    @Test
    fun `tokens never appear in output`() {
        shell.setEnvOverrides(mapOf("GH_TOKEN" to "secret-token-value"))
        assertFalse("secret-token-value" in run("echo \$GH_TOKEN").output)
    }

    @Test
    fun `a new turn starts in the project folder again`() {
        File(home, "sub").mkdirs()
        run("cd sub")
        assertEquals("sub", shell.movedTo?.name)
        shell.returnToBase()
        assertEquals(null, shell.movedTo)
    }

    @Test
    fun `package commands ignore redirects pipes and comments`() {
        assertEquals("pkg install -y python", ShellSyntax.withoutRedirects("pkg install -y python 2>&1 | tail -3").trim())
        assertEquals("pkg install a", ShellSyntax.withoutRedirects("pkg install a > /dev/null").trim())
        assertEquals(listOf("pkg install a"), ShellSyntax.split("# don't stop\npkg install a").map { it.text })
    }

    @Test
    fun `written files are recognised`() {
        val dir = File("/work/p")
        val home = File("/home/me")
        fun targets(command: String) = ShellWrites.targets(command, dir, home).map { it.path }
        assertEquals(listOf("/sdcard/a.txt"), targets("echo x > /sdcard/a.txt"))
        assertEquals(listOf("/work/p/log"), targets("npm test 2>&1 >> log"))
        assertEquals(listOf("/sdcard/b"), targets("cd /sdcard && echo 'a > c' | tee b"))
        assertEquals(listOf("/home/me/x"), targets("cp a.txt ~/x"))
        assertEquals(listOf("/work/p/src/a.kt"), targets("sed -i 's/a/b/' src/a.kt"))
        assertEquals(listOf("/work/x"), targets("mkdir ../x"))
        assertEquals(listOf("/tmp/y"), targets("curl -fsSLo /tmp/y https://a.b"))
        assertEquals(listOf("/work/p/page.html"), targets("cat > page.html <<'EOF'\n<b>/etc/x</b> > /etc/y\nEOF\nls"))
        assertEquals(emptyList<String>(), targets("grep -rn 'x => /y' src 2>/dev/null | head; node -e \"a => 1\""))
    }

    @Test
    fun `long output keeps its start and end`() {
        val buffer = OutputBuffer(10, 10)
        buffer.append("START" + "x".repeat(100) + "END")
        assertTrue(buffer.toString().startsWith("START"))
        assertTrue(buffer.toString().endsWith("END"))
    }
}
