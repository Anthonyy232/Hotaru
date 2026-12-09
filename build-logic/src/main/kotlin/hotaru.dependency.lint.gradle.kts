val lintTask = tasks.register("dependencyLint") {
    group = "verification"
    description = "Verifies that this module only depends on modules allowed by the architecture layering."
    // Everything the action needs is captured by value so the task is configuration-cache safe.
    val allowed = mapOf(
        ":core:domain" to listOf(),
        ":core:application" to listOf(":core:domain"),
        ":core:presentation" to listOf(":core:domain", ":core:application"),
        ":infra:" to listOf(":core:domain", ":core:application"),
        ":ui:kit" to listOf(":core:domain", ":core:presentation"),
        ":ui:screens" to listOf(":core:domain", ":core:application", ":core:presentation", ":ui:kit"),
        ":platform:" to listOf(":core:"),
        ":app:" to listOf(":core:", ":infra:jellyfin", ":infra:persistence", ":ui:", ":platform:"),
    )
    val forbiddenInCore = listOf("android", "com.android", "com.google.android", "org.jetbrains.compose", "com.meta", "org.jellyfin")
    val projectPath = project.path
    val mainConfigurations = project.configurations.filterNot { it.name.contains("test", ignoreCase = true) }
    val deps = mainConfigurations
        .flatMap { cfg -> cfg.dependencies.withType(ProjectDependency::class.java).map { it.path } }
        .distinct()
    val resolvedCoreGroups = if (!projectPath.startsWith(":core:")) {
        provider { emptyList<String>() }
    } else {
        val roots = listOf("compileClasspath", "runtimeClasspath").map { name ->
            project.configurations.named(name).flatMap { it.incoming.resolutionResult.rootComponent }
        }
        roots.first().zip(roots.last()) { compile, runtime ->
            val seen = mutableSetOf<ComponentIdentifier>()
            val pending = ArrayDeque(listOf(compile, runtime))
            while (pending.isNotEmpty()) {
                val component = pending.removeFirst()
                if (!seen.add(component.id)) continue
                component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { pending.add(it.selected) }
            }
            seen.filterIsInstance<ModuleComponentIdentifier>().map { it.group }.distinct().sorted()
        }
    }
    inputs.property("deps", deps)
    inputs.property("resolvedCoreGroups", resolvedCoreGroups)
    doLast {
        val rule = allowed.entries.firstOrNull { (prefix, _) -> projectPath.startsWith(prefix) } ?: error("No layering rule for $projectPath")
        val violations = deps.filter { dep -> rule.value.none { dep.startsWith(it) } }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Architecture violation in $projectPath: forbidden project dependencies $violations. " +
                    "Allowed prefixes: ${rule.value}.",
            )
        }
        if (projectPath.startsWith(":core:")) {
            val platformGroups = resolvedCoreGroups.get().filter { group -> forbiddenInCore.any { group.startsWith(it) } }
            if (platformGroups.isNotEmpty()) {
                throw GradleException("Architecture violation in $projectPath: core modules can't depend on $platformGroups.")
            }
        }
    }
}

tasks.matching { it.name == "check" }.configureEach { dependsOn(lintTask) }
