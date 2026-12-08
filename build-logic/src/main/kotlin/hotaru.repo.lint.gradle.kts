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
    @get:Input abstract val commitRange: Property<String>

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
        // absent in a shallow clone or after a force push
        val log = git("log", "--format=%h%x1f%s%x1f%b%x1e", commitRange.get()) ?: return emptyList<String>().also {
            logger.warn("repoLint: ${commitRange.get()} is not in this clone; commits not checked")
        }
        // Char.isWhitespace counts the separators, so only newlines are trimmed
        return log.split('\u001e').map { it.trim('\n') }.filter { it.isNotEmpty() }.flatMap { entry ->
            val (hash, subject, body) = entry.split('\u001f')
            buildList {
                if (!SUBJECT.matches(subject) || subject.length > MAX_SUBJECT) {
                    add("commit $hash \"$subject\": write `type: summary` or `type(scope): summary`, lowercase, imperative, no full stop, at most $MAX_SUBJECT characters; types are $TYPES")
                }
                if (AI_ATTRIBUTION.containsMatchIn("$subject\n$body")) add("commit $hash: no AI attribution in commits")
            }
        }
    }

    private companion object {
        val DOCS = setOf("README.md", "AGENTS.md", "SECURITY.md")
        val SIGNING_MATERIAL = Regex("""\.(jks|keystore|p12|pfx|pem|key)$|(^|/)(local|keystore)\.properties$""")
        val TEST_SOURCE = Regex("""/src/\w*[tT]est/""")
        const val TYPES = "feat fix refactor perf test docs style build ci chore merge"
        const val MAX_SUBJECT = 72
        val SUBJECT = Regex("""(${TYPES.replace(' ', '|')})(\([a-z0-9-]+\))?: [^A-Z\s].*[^.]""")
        val AI_ATTRIBUTION = Regex("""co-authored-by:.*(claude|anthropic|copilot|openai|codex|gemini|cursor)|generated with|🤖""", RegexOption.IGNORE_CASE)
    }
}

val repoLint = tasks.register<RepoLint>("repoLint") {
    group = "verification"
    description = "Checks tracked files and new commits against the repo's rules."
    root = layout.projectDirectory
    commitRange = providers.gradleProperty("commitRange").orElse("origin/main..HEAD")
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(repoLint) }
