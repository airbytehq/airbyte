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
 * connector does. It has one exception, which [ALLOWED_IN_TEST_FIXTURES] names: the class of the
 * conformance suite that collects the standard streams calls `System.setOut` and `System.setErr`
 * for the time of one call of a harness, and puts the earlier streams back. The main code has no
 * exception.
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
        assertEquals(emptyList<String>(), jvmWideReferences(ModuleFiles.mainOutput()))
        assertEquals(
            emptyList<String>(),
            jvmWideReferences(ModuleFiles.testFixturesOutput(), ALLOWED_IN_TEST_FIXTURES),
        )
    }

    /**
     * The exception is as narrow as it is written: the one class calls the two methods, so no entry
     * of it is left over, and no other class and no other method is covered by it.
     */
    @Test
    fun theOneExceptionIsTheCaptureOfTheStandardStreams() {
        val setOut = Method("java/lang/System", "setOut")
        val setErr = Method("java/lang/System", "setErr")
        assertEquals(
            mapOf(STANDARD_STREAMS_CLASS to listOf(setOut, setErr)),
            ALLOWED_IN_TEST_FIXTURES,
        )

        val capture: OutputFile =
            ModuleFiles.testFixturesOutput().single { it.name == STANDARD_STREAMS_CLASS }
        assertEquals(
            listOf("${capture.name} calls $setOut", "${capture.name} calls $setErr"),
            jvmWideReferences(listOf(capture)),
        )
        assertEquals(
            emptyList<String>(),
            ModuleFiles.mainOutput().filter { it.name == capture.name },
        )

        // The same calls in a class of another name are found.
        val other = OutputFile("io/airbyte/cdk/security/conformance/Other.class", capture.bytes)
        assertEquals(
            listOf("${other.name} calls $setOut", "${other.name} calls $setErr"),
            jvmWideReferences(listOf(other), ALLOWED_IN_TEST_FIXTURES),
        )
        // Another call in the class of that name is found.
        val subject: OutputFile = classFileOf(StandardStreamsSubject::class.java)
        assertEquals(
            listOf("$STANDARD_STREAMS_CLASS calls java/lang/System.setIn"),
            jvmWideReferences(
                listOf(OutputFile(STANDARD_STREAMS_CLASS, subject.bytes)),
                ALLOWED_IN_TEST_FIXTURES,
            ),
        )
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
        val systemProperties: OutputFile = classFileOf(SystemPropertiesObjectSubject::class.java)
        val streams: OutputFile = classFileOf(StandardStreamsSubject::class.java)
        val provider: OutputFile = classFileOf(SecurityProviderSubject::class.java)
        val tlsDefaults: OutputFile = classFileOf(TlsDefaultsSubject::class.java)
        val process: OutputFile = classFileOf(ProcessSubject::class.java)
        val exitHook: OutputFile = classFileOf(ExitHookSubject::class.java)
        val plain: OutputFile = classFileOf(PlainSubject::class.java)
        val found: List<String> =
            jvmWideReferences(
                listOf(
                    systemProperty,
                    systemProperties,
                    streams,
                    provider,
                    tlsDefaults,
                    process,
                    exitHook,
                    plain,
                ),
            )
        assertEquals(
            listOf(
                "${systemProperty.name} calls java/lang/System.setProperty",
                "${systemProperty.name} calls java/lang/System.setProperties",
                "${systemProperty.name} calls java/lang/System.clearProperty",
                "${systemProperties.name} calls java/lang/System.getProperties",
                "${streams.name} calls java/lang/System.setOut",
                "${streams.name} calls java/lang/System.setErr",
                "${streams.name} calls java/lang/System.setIn",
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

    /** @param allowed class file name to the methods of [JVM_WIDE_METHODS] that it may call. */
    private fun jvmWideReferences(
        output: List<OutputFile>,
        allowed: Map<String, List<Method>> = emptyMap(),
    ): List<String> =
        output
            .filter { it.isClass }
            .flatMap { file ->
                val references: ClassFileReferences = ClassFileReferences.parse(file.bytes)
                val exceptions: List<Method> = allowed[file.name].orEmpty()
                JVM_WIDE_METHODS.filter { references.calls(it) && it !in exceptions }
                    .map { "${file.name} calls $it" } +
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
                // The object that holds the system properties: whoever has it can change them.
                Method("java/lang/System", "getProperties"),
                // The standard streams of the JVM.
                Method("java/lang/System", "setOut"),
                Method("java/lang/System", "setErr"),
                Method("java/lang/System", "setIn"),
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

        const val STANDARD_STREAMS_CLASS =
            "io/airbyte/cdk/security/conformance/StandardStreams.class"

        /**
         * The one exception, in the test fixtures only: the `secrets` case of the conformance suite
         * looks at what a connector writes to `System.out` and `System.err`, so the class that
         * collects it puts its own streams in front of the two for the time of one call of a
         * harness. It may call these two methods and no other method of [JVM_WIDE_METHODS].
         */
        val ALLOWED_IN_TEST_FIXTURES: Map<String, List<Method>> =
            mapOf(
                STANDARD_STREAMS_CLASS to
                    listOf(
                        Method("java/lang/System", "setOut"),
                        Method("java/lang/System", "setErr"),
                    ),
            )
    }
}
