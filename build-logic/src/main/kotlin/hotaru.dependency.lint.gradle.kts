val lintTask =
    tasks.register("dependencyLint") {
        group = "verification"
        description = "Verifies that this module only depends on modules allowed by the architecture layering."
        val allowed =
            mapOf(
                ":core:domain" to listOf(),
                ":core:application" to listOf(":core:domain"),
                ":core:presentation" to listOf(":core:domain", ":core:application"),
                ":infra:" to listOf(":core:domain", ":core:application"),
                ":ui:kit" to listOf(":core:domain", ":core:presentation"),
                ":ui:screens" to listOf(":core:domain", ":core:application", ":core:presentation", ":ui:kit"),
                ":platform:" to listOf(":core:"),
                ":app:" to listOf(":core:", ":infra:jellyfin", ":infra:persistence", ":ui:", ":platform:"),
            )
        val forbiddenInCore =
            listOf("android", "com.android", "com.google.android", "org.jetbrains.compose", "com.meta", "org.jellyfin")
        val projectPath = project.path
        val mainConfigurations = project.configurations.filterNot { it.name.contains("test", ignoreCase = true) }
        val deps =
            mainConfigurations
                .flatMap { cfg -> cfg.dependencies.withType(ProjectDependency::class.java).map { it.path } }
                .distinct()
        val resolvedCoreGroups =
            if (!projectPath.startsWith(":core:")) {
                provider { emptyList<String>() }
            } else {
                val groups =
                    listOf("compileClasspath", "runtimeClasspath").map { name ->
                        project.configurations.named(name).map { configuration ->
                            configuration.incoming.resolutionResult.allComponents.mapNotNull {
                                (it.id as? ModuleComponentIdentifier)?.group
                            }
                        }
                    }
                groups.first().zip(groups.last()) { compile, runtime -> (compile + runtime).distinct().sorted() }
            }
        inputs.property("deps", deps)
        inputs.property("resolvedCoreGroups", resolvedCoreGroups)
        doLast {
            val rule =
                allowed.entries.firstOrNull { (prefix, _) -> projectPath.startsWith(prefix) }
                    ?: error("No layering rule for $projectPath")
            val violations = deps.filter { dep -> rule.value.none { dep.startsWith(it) } }
            if (violations.isNotEmpty()) {
                throw GradleException(
                    "Architecture violation in $projectPath: forbidden project dependencies $violations. " +
                        "Allowed prefixes: ${rule.value}."
                )
            }
            if (projectPath.startsWith(":core:")) {
                val platformGroups =
                    resolvedCoreGroups.get().filter { group -> forbiddenInCore.any { group.startsWith(it) } }
                if (platformGroups.isNotEmpty()) {
                    throw GradleException(
                        "Architecture violation in $projectPath: core modules can't depend on $platformGroups."
                    )
                }
            }
        }
    }

tasks.matching { it.name == "check" }.configureEach { dependsOn(lintTask) }
