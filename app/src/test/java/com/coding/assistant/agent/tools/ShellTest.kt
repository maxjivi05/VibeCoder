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
    fun `only git and gh commands get the token`() {
        val with = listOf(
            "git push", "cd x && git push", "FOO=1 git fetch", "FOO=1 BAR=2 git fetch", "echo y | gh auth status", "/usr/bin/git pull", "sh -c \"git pull\"",
            "bash -lc 'cd x; git pull'", "timeout 20 git clone a", "if git status; then ls; fi", "x=\$(git log)", "ls\ngit log", "(git log)", "xargs -n1 git add",
        )
        val without = listOf(
            "env > f", "cat .git/config", "cd /work/git/x && ls", "npm install", "pkg install git", "echo digit", "github x", "./git-tool", "git-tool", "ls legit",
        )
        with.forEach { assertTrue(it, ShellSyntax.runsGit(it)) }
        without.forEach { assertFalse(it, ShellSyntax.runsGit(it)) }
    }

    @Test
    fun `the token stays out of other commands`() {
        shell.setEnvOverrides(mapOf("GH_TOKEN" to "secret-token", "GIT_TERMINAL_PROMPT" to "0"))
        assertEquals("none 0", run("echo \${GH_TOKEN:-none} \$GIT_TERMINAL_PROMPT").output.trim())
        assertEquals("***", run("true || git x; echo \${GH_TOKEN:-none}").output.trim())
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

    @Test
    fun `package commands are found behind wrappers`() {
        assertEquals("pkg install node", ShellSyntax.unwrapped("timeout 180 pkg install node"))
        assertEquals("pkg install node", ShellSyntax.unwrapped("sudo DEBIAN_FRONTEND=x timeout -k 5 3m pkg install node"))
        assertEquals("time.sh pkg", ShellSyntax.unwrapped("time.sh pkg"))
        assertEquals("env", ShellSyntax.unwrapped("env"))
    }

    @Test
    fun `a missing program comes with a way forward`() {
        fun hint(output: String) = ShellSyntax.missingToolHint(output).orEmpty()
        assertTrue("pkg install node'" in hint("/system/bin/sh: node: inaccessible or not found"))
        assertTrue("pkg install tcc'" in hint("sh: 1: gcc: not found\nmore"))
        assertTrue("pkg install jq'" in hint("/system/bin/sh: <stdin>[3]: jq: inaccessible or not found"))
        assertTrue("git tool" in hint("/system/bin/sh: git: inaccessible or not found"))
        assertEquals("", hint("Error: page not found"))
    }

    @Test
    fun `system programs keep the system's own libraries`() {
        val installed = tmp.newFolder("lib")
        val system = tmp.newFolder("system")
        val own = File(tmp.root, "syslib")
        listOf("libcrypto.so.4", "libcurl.so").forEach { File(installed, it).writeText("x") }
        listOf("libcrypto.so", "libcurl.so", "libz.so").forEach { File(system, it).writeText("y") }
        java.nio.file.Files.createSymbolicLink(File(installed, "libcrypto.so").toPath(), File("libcrypto.so.4").toPath())
        assertEquals(listOf("libcrypto.so"), SystemLibs.linkInto(installed, own, system).list().orEmpty().toList())
        assertEquals("y", File(own, "libcrypto.so").readText())
        File(installed, "libcrypto.so").delete()
        assertEquals(0, SystemLibs.linkInto(installed, own, system).list().orEmpty().size)
        assertEquals("y", File(system, "libcrypto.so").readText())
    }
}
