import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    base
}

abstract class RepoLint : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Internal abstract val root: DirectoryProperty

    private fun git(vararg args: String): String? {
        val out = ByteArrayOutputStream()
        val result = exec.exec {
            workingDir = root.get().asFile
            commandLine("git", *args)
            standardOutput = out
            errorOutput = ByteArrayOutputStream()
            isIgnoreExitValue = true
        }
        return out.toString(Charsets.UTF_8).takeIf { result.exitValue == 0 }
    }

    @TaskAction
    fun lint() {
        val files = checkNotNull(git("ls-files")) { "git ls-files failed" }.lines().filter { it.isNotBlank() }
        val problems = files.flatMap(::fileProblems) + commitProblems()
        if (problems.isNotEmpty()) throw GradleException("Repo lint:\n" + problems.joinToString("\n") { "  $it" })
    }

    private fun fileProblems(path: String): List<String> = buildList {
        if (path.endsWith(".md") && path !in DOCS && !path.startsWith(".github/")) {
            add("$path: the only docs are ${DOCS.joinToString()}; notes, plans, audits and reports stay out of the repo")
        }
        if (SIGNING_MATERIAL.containsMatchIn(path)) add("$path: signing material and credentials are never committed")
        val file = root.get().file(path).asFile
        if (!file.isFile) return@buildList
        if (path.endsWith(".kt")) {
            val text = file.readText()
            if (TEST_SOURCE.containsMatchIn(path) && "Thread.sleep(" in text) add("$path: tests wait on fake time or an event, never Thread.sleep")
            if (!path.startsWith("ui/kit/") && "Color(0x" in text) add("$path: colours are defined once, in ui/kit")
        }
        if (path.startsWith(".github/") && path.endsWith(".yml")) {
            val lines = file.readLines()
            lines.filter { USES.containsMatchIn(it) && !PINNED_USES.containsMatchIn(it) && !LOCAL_USES.containsMatchIn(it) }.forEach {
                add("$path: '${it.trim()}' is pinned to a full commit SHA followed by its full version, like '@<sha> # v1.2.3'")
            }
            if (path.startsWith(".github/workflows/") && lines.count { RUNS_ON.containsMatchIn(it) } != lines.count { TIMEOUT.containsMatchIn(it) }) {
                add("$path: every job sets timeout-minutes")
            }
        }
    }

    private fun commitProblems(): List<String> {
        val errors = ByteArrayOutputStream()
        val result = exec.exec {
            workingDir = root.get().asFile
            commandLine("git", "-c", "alias.x=!sh .githooks/check-commits", "x")
            errorOutput = errors
            isIgnoreExitValue = true
        }
        return errors.toString(Charsets.UTF_8).trim().lines().takeIf { result.exitValue != 0 }.orEmpty()
    }

    private companion object {
        val DOCS = setOf("README.md", "AGENTS.md", "SECURITY.md")
        val SIGNING_MATERIAL = Regex("""\.(jks|keystore|p12|pfx|pem|key)$|(^|/)(local|keystore)\.properties$""")
        val TEST_SOURCE = Regex("""/src/\w*[tT]est/""")
        val USES = Regex("""^\s*(- )?uses:""")
        val PINNED_USES = Regex("""uses: [\w./-]+@[0-9a-f]{40} # v\d+\.\d+\.\d+$""")
        val LOCAL_USES = Regex("""uses: \./""")
        val RUNS_ON = Regex("""^\s+runs-on:""")
        val TIMEOUT = Regex("""^\s+timeout-minutes:""")
    }
}

val repoLint = tasks.register<RepoLint>("repoLint") {
    group = "verification"
    description = "Checks tracked files and new commits against the repo's rules."
    root = layout.projectDirectory
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(repoLint) }
