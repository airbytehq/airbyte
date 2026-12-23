/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.policy.CloudConnectionPolicy
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** A source file of this module. [path] is relative to the module directory, with `/`. */
internal class SourceFile(val path: String, val text: String) {
    /** The import statements of the file, without the `import` keyword. */
    val imports: List<String> by lazy {
        text.lines().mapNotNull { line -> IMPORT.matchEntire(line)?.groupValues?.get(1) }
    }

    override fun toString(): String = path

    private companion object {
        val IMPORT = Regex("""\s*import\s+(?:static\s+)?([\w.*`]+).*""")
    }
}

/** A file of the compiled output of a source set. [name] is relative to the output root. */
internal class OutputFile(val name: String, val bytes: ByteArray) {
    val isClass: Boolean
        get() = name.endsWith(".class")

    override fun toString(): String = name
}

/**
 * The sources and the compiled output of this module, for the tests that check what the module must
 * not contain.
 *
 * The output is read from the class path of the test: every entry that lies in the build directory
 * of the module, a directory or a jar, belongs to the source set its location names. Each function
 * fails when it finds nothing, so that a check cannot pass over an empty set.
 */
internal object ModuleFiles {
    private const val ANCHOR_SOURCE =
        "src/main/kotlin/io/airbyte/cdk/security/policy/CloudConnectionPolicy.kt"

    /** The directory of the module. */
    val moduleDirectory: Path by lazy {
        val candidates: List<Path> =
            generateSequence(Paths.get("").toAbsolutePath()) { it.parent }.toList() +
                generateSequence(codeSource(CloudConnectionPolicy::class.java)) { it.parent }
                    .toList()
        candidates.firstOrNull { it.resolve(ANCHOR_SOURCE).isRegularFile() }
            ?: throw IllegalStateException("Cannot find the module directory from $candidates")
    }

    /** The Kotlin and Java sources of the main source set. */
    fun mainSources(): List<SourceFile> = sources("main")

    /** The Kotlin and Java sources of the testFixtures source set. */
    fun testFixturesSources(): List<SourceFile> = sources("testFixtures")

    /** Classes and resources of the main source set. */
    fun mainOutput(): List<OutputFile> = output("main", CloudConnectionPolicy::class.java)

    /** Classes and resources of the testFixtures source set. */
    fun testFixturesOutput(): List<OutputFile> =
        output("testFixtures", TestCertificateAuthority::class.java)

    private fun sources(sourceSet: String): List<SourceFile> {
        val root: Path = moduleDirectory.resolve("src").resolve(sourceSet)
        val found: List<SourceFile> =
            Files.walk(root).use { paths ->
                paths
                    .filter { it.isRegularFile() && it.extension in SOURCE_EXTENSIONS }
                    .map {
                        SourceFile(
                            moduleDirectory.relativize(it).invariantSeparatorsPathString,
                            it.readText(),
                        )
                    }
                    .toList()
            }
        check(found.isNotEmpty()) { "No source file in $root" }
        return found.sortedBy { it.path }
    }

    private fun output(sourceSet: String, anchor: Class<*>): List<OutputFile> {
        val roots: List<Path> = outputRoots(sourceSet)
        val anchorRoot: Path = codeSource(anchor)
        check(anchorRoot in roots) {
            "${anchor.name} was loaded from $anchorRoot, which is not one of the $sourceSet " +
                "output locations $roots"
        }
        val found: List<OutputFile> = roots.flatMap { read(it) }
        check(found.any { it.isClass }) { "No class file in $roots" }
        return found.sortedBy { it.name }
    }

    /** The class path entries that hold the output of [sourceSet]. */
    private fun outputRoots(sourceSet: String): List<Path> {
        val buildDirectory: Path = moduleDirectory.resolve("build")
        return System.getProperty("java.class.path")
            .split(File.pathSeparator)
            .filter { it.isNotBlank() }
            .map { Paths.get(it).toAbsolutePath().normalize() }
            .filter { it.startsWith(buildDirectory) && Files.exists(it) }
            .filter { sourceSetOf(buildDirectory.relativize(it)) == sourceSet }
            .distinct()
    }

    /**
     * The source set of a location in the build directory: `classes/<language>/<sourceSet>`,
     * `resources/<sourceSet>`, `generated/**/<sourceSet>/...` or `libs/<module>-<version>.jar`
     * (`-test-fixtures.jar` for the testFixtures).
     */
    private fun sourceSetOf(relative: Path): String? {
        val segments: List<String> = relative.map { it.toString() }
        if (segments.first() == "libs") {
            val jar: String = segments.last()
            return when {
                !jar.endsWith(".jar") -> null
                jar.endsWith("-test-fixtures.jar") -> "testFixtures"
                else -> "main"
            }
        }
        return SOURCE_SETS.firstOrNull { it in segments }
    }

    private fun read(root: Path): List<OutputFile> =
        if (root.isDirectory()) {
            readTree(root)
        } else {
            FileSystems.newFileSystem(root).use { jar -> readTree(jar.getPath("/")) }
        }

    private fun readTree(root: Path): List<OutputFile> =
        Files.walk(root).use { paths ->
            paths
                .filter { it.isRegularFile() }
                .map {
                    OutputFile(
                        root.relativize(it).invariantSeparatorsPathString,
                        Files.readAllBytes(it),
                    )
                }
                .toList()
        }

    private fun codeSource(type: Class<*>): Path =
        Paths.get(type.protectionDomain.codeSource.location.toURI()).toAbsolutePath().normalize()

    private val SOURCE_EXTENSIONS = setOf("kt", "kts", "java", "groovy")
    private val SOURCE_SETS = listOf("main", "testFixtures", "test")
}
