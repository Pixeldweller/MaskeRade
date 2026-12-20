plugins {
    id("java")
    id("org.jetbrains.intellij.platform") version "2.10.2"
}

group = "com.pixeldweller"
version = "0.4.1"

repositories {
    // JUnit 4 is needed at test runtime by the IntelliJ test class loader; it is taken from the local Maven repository
    mavenLocal {
        content {
            includeGroup("junit")
            includeGroup("org.hamcrest")
        }
    }
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// -PlocalIdePath=/path/to/idea (or gradle.properties) uses an installed IDE instead of downloading one
val localIdePath: String? = providers.gradleProperty("localIdePath").orNull

dependencies {
    intellijPlatform {
        if (localIdePath != null) local(localIdePath) else intellijIdea("2025.3.4")
        bundledPlugin("com.intellij.java")
    }

    // plain JUnit for the IntelliJ-free core (veil, scan, mirror) — already in the local Gradle cache
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.3")
    testRuntimeOnly("junit:junit:4.13.2")
}

intellijPlatform {
    // the matching java-compiler-ant-tasks for a local IDE build is usually not cached (offline)
    instrumentCode = localIdePath == null

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "252.25557"
        }

        changeNotes = """
            0.4.1: "Keep in Mirror…" in Unveil Changes: changes made in the mirror by hand (traces removed) become its
            baseline — not unveiled, not shown when comparing, applied again on "Refresh Baseline" (a file whose
            adjustment no longer fits is left out, never shown unadjusted). The earlier versions are removed from the
            mirror's git history; the agent could read them with git diff before.<br/>
            0.4:"Missing Files…": every file of the original that is not in the mirror, with the reason (which
            exclusion rule, binary, size limit, not reversible, not readable, link, deleted in the mirror, new) and a
            summary by reason; "Fill In Selected" veils chosen files into the existing mirror and adds them to its
            baseline without touching the agent's changes. Exclusion rules starting with '!' take a path back in, even
            one the defaults exclude (a package named "build"). Links and unreadable files are listed in the report
            instead of being skipped silently. A collision names the placeholder that already occurs in the original
            and its term; creating the mirror warns about terms and placeholders that are everyday words or code
            tokens ("it" → "org").<br/>
            0.3: Veil a single file or selection with a preview and Copy to Clipboard; stylized names like
            "eBay" or "iPhone" are veiled literally (as written, lower, UPPER); skipped terms are shown.<br/>
            0.2: Compare any two folders (veiled or not) and save the difference as a patch, with file selection;
            "Save as Patch…" when unveiling; compact mirror and plain compact export (no renaming); agent guards
            optional; much faster scanner on large projects (no hang on minified / lock files, short read actions,
            at most 2000 candidates); unreadable files are skipped instead of aborting; fixes for IntelliJ 2025
            threading ("Access is allowed from write thread only"); size limit for files.<br/>
            0.1-alpha: Initial release — term list with automatic spellings, candidate scanner,
            pseudonymized mirror of the project for AI agents and unveiling of their changes.
        """.trimIndent()
    }
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "21"
        targetCompatibility = "21"
        options.encoding = "UTF-8"
        options.compilerArgs.add("-Xlint:deprecation")
    }

    test {
        useJUnitPlatform()
        // the end-to-end test works on a copy of the sample project next to the plugin
        systemProperty("maskerade.sample", layout.projectDirectory.dir("../MaskeRade-sample").asFile.absolutePath)
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
