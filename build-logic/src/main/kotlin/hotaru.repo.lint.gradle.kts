import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    base
}

/** Repo rules no compiler sees: which files may be tracked, what sources may contain, how commits are written. */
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
        if (path.endsWith(".kt")) {
            val text = root.get().file(path).asFile.readText()
            if (TEST_SOURCE.containsMatchIn(path) && "Thread.sleep(" in text) add("$path: tests wait on fake time or an event, never Thread.sleep")
            if (!path.startsWith("ui/kit/") && "Color(0x" in text) add("$path: colours are defined once, in ui/kit")
        }
    }

    private fun commitProblems(): List<String> {
        val errors = ByteArrayOutputStream()
        val result = exec.exec {
            workingDir = root.get().asFile
            // through git, for its sh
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
    }
}

val repoLint = tasks.register<RepoLint>("repoLint") {
    group = "verification"
    description = "Checks tracked files and new commits against the repo's rules."
    root = layout.projectDirectory
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(repoLint) }
