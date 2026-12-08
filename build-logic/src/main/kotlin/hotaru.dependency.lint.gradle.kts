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
    // core stays portable: no Android, Compose, Spatial SDK or Jellyfin SDK types
    val forbiddenInCore = listOf("android", "com.android", "com.google.android", "org.jetbrains.compose", "com.meta", "org.jellyfin")
    val projectPath = project.path
    val mainConfigurations = project.configurations.filterNot { it.name.contains("test", ignoreCase = true) }
    val deps = mainConfigurations
        .flatMap { cfg -> cfg.dependencies.withType(ProjectDependency::class.java).map { it.path } }
        .distinct()
    val externalGroups = mainConfigurations
        .flatMap { cfg -> cfg.dependencies.withType(ExternalModuleDependency::class.java).mapNotNull { it.group } }
        .distinct()
    inputs.property("deps", deps)
    inputs.property("externalGroups", externalGroups)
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
            val platformGroups = externalGroups.filter { group -> forbiddenInCore.any { group.startsWith(it) } }
            if (platformGroups.isNotEmpty()) {
                throw GradleException("Architecture violation in $projectPath: core modules can't depend on $platformGroups.")
            }
        }
    }
}

tasks.matching { it.name == "check" }.configureEach { dependsOn(lintTask) }
