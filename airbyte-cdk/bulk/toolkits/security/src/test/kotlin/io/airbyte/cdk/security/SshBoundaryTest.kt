/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The toolkit contains no SSH code. Its one reference to the SSH package of the base is the
 * extension `isTunnel()`, which tells whether a configuration has a tunnel; nothing refers to the
 * SSH client library.
 *
 * The rule is checked twice, in the main and testFixtures source sets: on the import statements of
 * the sources, and on the compiled classes, where a fully qualified name or an inferred type also
 * shows.
 */
class SshBoundaryTest {

    @Test
    fun onlyThePolicyFileImportsTheBaseSshPackage() {
        val sources: List<SourceFile> =
            ModuleFiles.mainSources() + ModuleFiles.testFixturesSources()
        assertEquals(emptyList<String>(), baseSshImports(sources))
    }

    @Test
    fun thePolicyFileDeclaresIsTunnel() {
        // Keeps the exception of the rule in step with the code: the file exists, and it is the
        // one that refers to the SSH package.
        val policyFile: SourceFile = ModuleFiles.mainSources().single { it.path == POLICY_SOURCE }
        assertTrue(policyFile.imports.any { it.startsWith("$BASE_SSH_PACKAGE.") })
        assertTrue(policyFile.text.contains("fun SshTunnelMethodConfiguration?.isTunnel()"))
        val policyClass: OutputFile = ModuleFiles.mainOutput().single { it.name == POLICY_CLASS }
        assertTrue(ClassFileReferences.parse(policyClass.bytes).mentionsPackage(BASE_SSH_PATH))
    }

    @Test
    fun noSourceImportsTheSshClientLibrary() {
        val sources: List<SourceFile> =
            ModuleFiles.mainSources() + ModuleFiles.testFixturesSources()
        assertEquals(emptyList<String>(), sshClientImports(sources))
    }

    @Test
    fun onlyThePolicyClassRefersToTheBaseSshPackage() {
        val output: List<OutputFile> = ModuleFiles.mainOutput() + ModuleFiles.testFixturesOutput()
        assertEquals(emptyList<String>(), baseSshReferences(output))
    }

    @Test
    fun noClassRefersToTheSshClientLibrary() {
        val output: List<OutputFile> = ModuleFiles.mainOutput() + ModuleFiles.testFixturesOutput()
        assertEquals(emptyList<String>(), sshClientReferences(output))
    }

    @Test
    fun theChecksFindAnImport() {
        val other =
            SourceFile(
                "src/main/kotlin/io/airbyte/cdk/security/Other.kt",
                """
                package io.airbyte.cdk.security

                import io.airbyte.cdk.ssh.SshNoTunnelMethod
                import org.apache.sshd.client.SshClient
                """
                    .trimIndent(),
            )
        val policy = SourceFile(POLICY_SOURCE, "import io.airbyte.cdk.ssh.SshNoTunnelMethod\n")
        val wildcard = SourceFile("src/testFixtures/kotlin/A.kt", "import io.airbyte.cdk.ssh.*\n")
        val similar = SourceFile("src/main/kotlin/B.kt", "import io.airbyte.cdk.sshx.Thing\n")

        assertEquals(
            listOf(
                "${other.path} imports io.airbyte.cdk.ssh.SshNoTunnelMethod",
                "${wildcard.path} imports io.airbyte.cdk.ssh.*",
            ),
            baseSshImports(listOf(other, policy, wildcard, similar)),
        )
        assertEquals(
            listOf("${other.path} imports org.apache.sshd.client.SshClient"),
            sshClientImports(listOf(other, policy, wildcard, similar)),
        )
    }

    @Test
    fun theChecksFindAReference() {
        val subject: OutputFile = classFileOf(SshSubject::class.java)
        val plain: OutputFile = classFileOf(PlainSubject::class.java)
        assertEquals(listOf(subject.name), baseSshReferences(listOf(subject, plain)))
        // The same class file under the name of the policy class is the one exception.
        assertEquals(
            emptyList<String>(),
            baseSshReferences(listOf(OutputFile(POLICY_CLASS, subject.bytes))),
        )
        assertEquals(emptyList<String>(), sshClientReferences(listOf(subject, plain)))

        // A class that names a type of the SSH client library is found, under any name: the
        // library has no exception.
        val client: OutputFile = classFileOf(SshClientSubject::class.java)
        assertEquals(listOf(client.name), sshClientReferences(listOf(subject, client, plain)))
        assertEquals(
            listOf(POLICY_CLASS),
            sshClientReferences(listOf(OutputFile(POLICY_CLASS, client.bytes))),
        )
        assertEquals(emptyList<String>(), baseSshReferences(listOf(client)))
    }

    private fun baseSshImports(sources: List<SourceFile>): List<String> =
        sources
            .filter { it.path != POLICY_SOURCE }
            .flatMap { file -> importsOf(file, BASE_SSH_PACKAGE) }

    private fun sshClientImports(sources: List<SourceFile>): List<String> =
        sources.flatMap { file ->
            importsOf(file, SSH_CLIENT_PACKAGE)
        }

    private fun importsOf(file: SourceFile, packageName: String): List<String> =
        file.imports
            .filter { it == packageName || it.startsWith("$packageName.") }
            .map { "${file.path} imports $it" }

    private fun baseSshReferences(output: List<OutputFile>): List<String> =
        output
            .filter { it.isClass && it.name != POLICY_CLASS }
            .filter { ClassFileReferences.parse(it.bytes).mentionsPackage(BASE_SSH_PATH) }
            .map { it.name }

    private fun sshClientReferences(output: List<OutputFile>): List<String> =
        output
            .filter { it.isClass }
            .filter { ClassFileReferences.parse(it.bytes).mentionsPackage(SSH_CLIENT_PATH) }
            .map { it.name }

    private companion object {
        const val POLICY_SOURCE =
            "src/main/kotlin/io/airbyte/cdk/security/policy/CloudConnectionPolicy.kt"
        const val POLICY_CLASS = "io/airbyte/cdk/security/policy/CloudConnectionPolicyKt.class"
        const val BASE_SSH_PACKAGE = "io.airbyte.cdk.ssh"
        const val BASE_SSH_PATH = "io/airbyte/cdk/ssh"
        const val SSH_CLIENT_PACKAGE = "org.apache.sshd"
        const val SSH_CLIENT_PATH = "org/apache/sshd"
    }
}
