/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import io.airbyte.cdk.security.ClassFileReferences.Method
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Nothing in the toolkit acts because the jar is on the class path: a connector gets a behaviour
 * only by calling a function of the toolkit.
 *
 * Three rules are checked on the compiled output of the main and testFixtures source sets, so that
 * every class present when the tests run is covered, whichever component it belongs to:
 * - no class carries a dependency injection annotation, and no bean definition was generated;
 * - neither source set has a service loader entry or a Micronaut resource;
 * - no class changes a setting of the whole JVM, starts a process, or leaves a file to be deleted
 *   when the JVM exits.
 *
 * The third rule holds for the test fixtures too: they run in the JVM of the connector that a test
 * exercises, where a JVM-wide setting, such as a default trust store, would change what the
 * connector does.
 */
class NoAmbientBehaviourTest {

    @Test
    fun noClassCarriesAnInjectionAnnotation() {
        val output: List<OutputFile> = ModuleFiles.mainOutput() + ModuleFiles.testFixturesOutput()
        assertEquals(emptyList<String>(), injectionReferences(output))
    }

    @Test
    fun noSourceImportsAnInjectionAnnotation() {
        val sources: List<SourceFile> =
            ModuleFiles.mainSources() + ModuleFiles.testFixturesSources()
        assertEquals(emptyList<String>(), injectionImports(sources))
    }

    @Test
    fun noServiceLoaderEntryAndNoMicronautResource() {
        val output: List<OutputFile> = ModuleFiles.mainOutput() + ModuleFiles.testFixturesOutput()
        assertEquals(emptyList<String>(), discoveryResources(output))
    }

    @Test
    fun noClassChangesAJvmWideSettingOrStartsAProcess() {
        val output: List<OutputFile> = ModuleFiles.mainOutput() + ModuleFiles.testFixturesOutput()
        assertEquals(emptyList<String>(), jvmWideReferences(output))
    }

    /** The scans read the classes of every component, in both source sets. */
    @Test
    fun theChecksReadEveryComponent() {
        val main: List<String> = ModuleFiles.mainOutput().map { it.name }
        val testFixtures: List<String> = ModuleFiles.testFixturesOutput().map { it.name }
        val prefix = "io/airbyte/cdk/security"
        assertEquals(
            emptyList<String>(),
            listOf(
                    "$prefix/pem/PemCertificates.class",
                    "$prefix/pem/PemPrivateKeys.class",
                    "$prefix/material/TrustMaterial.class",
                    "$prefix/material/ClientIdentity.class",
                    "$prefix/material/KeyStoreFile.class",
                    "$prefix/material/GeneratedSecret.class",
                    "$prefix/material/PrivateMaterialFiles.class",
                    "$prefix/host/CloudHostCheck.class",
                    "$prefix/policy/CloudConnectionPolicy.class",
                )
                .filter { it !in main },
        )
        assertEquals(
            emptyList<String>(),
            listOf(
                    "$prefix/certs/TestCertificateAuthority.class",
                    "$prefix/certs/TestIdentity.class",
                    "$prefix/fixtures/postgres/PostgresTlsFixture.class",
                    "$prefix/fixtures/mssql/SqlServerTlsFixture.class",
                    "$prefix/conformance/TlsConformanceTest.class",
                    "$prefix/conformance/TlsConformanceSuite.class",
                    "$prefix/conformance/ConnectorOperations.class",
                    "$prefix/conformance/LogCollector.class",
                    "$prefix/conformance/contracts/PostgresTlsContract.class",
                    "$prefix/conformance/contracts/SqlServerTlsContract.class",
                )
                .filter { it !in testFixtures },
        )
        assertEquals(
            emptyList<String>(),
            main.filter { it in testFixtures && it.endsWith(".class") },
        )
    }

    @Test
    fun theChecksFindAnInjectionAnnotation() {
        val subject: OutputFile = classFileOf(InjectionSubject::class.java)
        val plain: OutputFile = classFileOf(PlainSubject::class.java)
        assertEquals(
            listOf("${subject.name} refers to jakarta/inject"),
            injectionReferences(listOf(subject, plain)),
        )

        val source =
            SourceFile(
                "src/main/kotlin/A.kt",
                """
                import io.micronaut.context.annotation.Factory
                import jakarta.inject.Singleton
                import java.security.KeyStore
                """
                    .trimIndent(),
            )
        assertEquals(
            listOf(
                "${source.path} imports io.micronaut.context.annotation.Factory",
                "${source.path} imports jakarta.inject.Singleton",
            ),
            injectionImports(listOf(source)),
        )
    }

    @Test
    fun theChecksFindADiscoveryResource() {
        val output: List<OutputFile> =
            listOf(
                OutputFile("META-INF/services/java.sql.Driver", ByteArray(0)),
                OutputFile(
                    "META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference/a.B",
                    ByteArray(0),
                ),
                OutputFile("META-INF/bulk-cdk-toolkit-security.kotlin_module", ByteArray(0)),
                OutputFile("io/airbyte/cdk/security/example.properties", ByteArray(0)),
            )
        assertEquals(
            listOf(
                "META-INF/services/java.sql.Driver",
                "META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference/a.B",
            ),
            discoveryResources(output),
        )
    }

    @Test
    fun theChecksFindAJvmWideSettingAndAProcess() {
        val systemProperty: OutputFile = classFileOf(SystemPropertySubject::class.java)
        val provider: OutputFile = classFileOf(SecurityProviderSubject::class.java)
        val tlsDefaults: OutputFile = classFileOf(TlsDefaultsSubject::class.java)
        val process: OutputFile = classFileOf(ProcessSubject::class.java)
        val exitHook: OutputFile = classFileOf(ExitHookSubject::class.java)
        val plain: OutputFile = classFileOf(PlainSubject::class.java)
        val found: List<String> =
            jvmWideReferences(
                listOf(systemProperty, provider, tlsDefaults, process, exitHook, plain),
            )
        assertEquals(
            listOf(
                "${systemProperty.name} calls java/lang/System.setProperty",
                "${systemProperty.name} calls java/lang/System.setProperties",
                "${systemProperty.name} calls java/lang/System.clearProperty",
                "${provider.name} calls java/security/Security.addProvider",
                "${provider.name} calls java/security/Security.insertProviderAt",
                "${provider.name} calls java/security/Security.removeProvider",
                "${provider.name} calls java/security/Security.setProperty",
                "${tlsDefaults.name} calls javax/net/ssl/SSLContext.setDefault",
                "${tlsDefaults.name} calls " +
                    "javax/net/ssl/HttpsURLConnection.setDefaultSSLSocketFactory",
                "${tlsDefaults.name} calls " +
                    "javax/net/ssl/HttpsURLConnection.setDefaultHostnameVerifier",
                "${process.name} calls java/lang/Runtime.exec",
                "${process.name} uses java/lang/ProcessBuilder",
                "${process.name} uses java/lang/Process",
                "${exitHook.name} calls java/io/File.deleteOnExit",
            ),
            found,
        )
        // Every forbidden method and class has a subject that the check finds.
        assertEquals(JVM_WIDE_METHODS.size + PROCESS_CLASSES.size, found.size)
    }

    private fun injectionReferences(output: List<OutputFile>): List<String> =
        output
            .filter { it.isClass }
            .flatMap { file ->
                val references: ClassFileReferences = ClassFileReferences.parse(file.bytes)
                INJECTION_PACKAGES.filter { references.mentionsPackage(it) }
                    .map { "${file.name} refers to $it" }
            }

    private fun injectionImports(sources: List<SourceFile>): List<String> {
        val packages: List<String> = INJECTION_PACKAGES.map { it.replace('/', '.') }
        return sources.flatMap { file ->
            file.imports
                .filter { import -> packages.any { import.startsWith("$it.") } }
                .map { "${file.path} imports $it" }
        }
    }

    private fun discoveryResources(output: List<OutputFile>): List<String> =
        output.map { it.name }.filter { name -> DISCOVERY_DIRECTORIES.any { name.startsWith(it) } }

    private fun jvmWideReferences(output: List<OutputFile>): List<String> =
        output
            .filter { it.isClass }
            .flatMap { file ->
                val references: ClassFileReferences = ClassFileReferences.parse(file.bytes)
                JVM_WIDE_METHODS.filter { references.calls(it) }.map { "${file.name} calls $it" } +
                    PROCESS_CLASSES.filter { references.usesClass(it) }
                        .map { "${file.name} uses $it" }
            }

    private companion object {
        /**
         * The packages of the dependency injection annotations (`@Singleton`, `@Inject`, `@Named`,
         * `@Factory`, `@Bean`, `@Requires`, `@ConfigurationProperties`, `@EachProperty`,
         * `@Context`, `@Primary`, `@Replaces`, `@EventListener` and the others next to them), and
         * the package of the types a generated bean definition extends.
         */
        val INJECTION_PACKAGES =
            listOf(
                "jakarta/inject",
                "javax/inject",
                "io/micronaut/context/annotation",
                "io/micronaut/runtime/event/annotation",
                "io/micronaut/inject",
            )

        val DISCOVERY_DIRECTORIES = listOf("META-INF/services/", "META-INF/micronaut/")

        val JVM_WIDE_METHODS =
            listOf(
                Method("java/lang/System", "setProperty"),
                Method("java/lang/System", "setProperties"),
                Method("java/lang/System", "clearProperty"),
                Method("java/security/Security", "addProvider"),
                Method("java/security/Security", "insertProviderAt"),
                Method("java/security/Security", "removeProvider"),
                Method("java/security/Security", "setProperty"),
                Method("javax/net/ssl/SSLContext", "setDefault"),
                Method("javax/net/ssl/HttpsURLConnection", "setDefaultSSLSocketFactory"),
                Method("javax/net/ssl/HttpsURLConnection", "setDefaultHostnameVerifier"),
                Method("java/lang/Runtime", "exec"),
                Method("java/io/File", "deleteOnExit"),
            )

        val PROCESS_CLASSES = listOf("java/lang/ProcessBuilder", "java/lang/Process")
    }
}
