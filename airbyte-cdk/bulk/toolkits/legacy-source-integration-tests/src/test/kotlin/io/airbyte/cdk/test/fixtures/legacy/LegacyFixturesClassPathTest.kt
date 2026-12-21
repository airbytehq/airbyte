/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.test.fixtures.legacy

import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.jar.JarFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The legacy test fixtures are on the test class path of a connector together with the CDK core,
 * and a class path has no order that a connector can rely on. So the fixtures must not define a
 * class that the core defines: the JVM would take one of the two definitions for both.
 *
 * The fixtures once carried a copy of `ConnectorErrorException.kt` of the core, in the package of
 * the core. The copy was not used by the fixtures. When the core made `ConfigErrorException` open
 * for `SshTunnelConfigErrorException`, the copy stayed final, and a connector test that had the
 * fixtures ahead of the core could not load any class of the SSH tunnel: "cannot inherit from final
 * class".
 */
class LegacyFixturesClassPathTest {

    /** Where the fixtures are: a jar or a directory of classes. */
    private val fixturesLocation: File =
        File(ConnectorExceptionHandler::class.java.protectionDomain.codeSource.location.toURI())

    private val fixtureClassResources: List<String> =
        if (fixturesLocation.isDirectory) {
            fixturesLocation
                .walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") }
                .map { it.relativeTo(fixturesLocation).invariantSeparatorsPath }
                .toList()
        } else {
            JarFile(fixturesLocation).use { jar ->
                jar.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList()
            }
        }

    @Test
    fun `the fixtures define no class that another module on the class path defines`() {
        assertTrue(fixtureClassResources.size > 100, "found the classes of $fixturesLocation")
        val classLoader: ClassLoader = javaClass.classLoader
        val definedTwice: Map<String, List<URL>> =
            fixtureClassResources
                .associateWith { classLoader.getResources(it).toList() }
                .filterValues { it.size != 1 }
        assertEquals(emptyMap<String, List<URL>>(), definedTwice)
    }

    @Test
    fun `the fixtures declare classes in their own package only`() {
        val ownPackage = "io/airbyte/cdk/test/fixtures/legacy/"
        assertEquals(
            emptyList<String>(),
            fixtureClassResources.filterNot { it.startsWith(ownPackage) },
        )
    }

    @Test
    fun `the SSH tunnel classes of the core load with the fixtures ahead on the class path`() {
        val classPath: List<File> =
            System.getProperty("java.class.path").split(File.pathSeparator).map { File(it) }
        val coreLocation =
            File(
                Class.forName("io.airbyte.cdk.ssh.SshTunnelManager")
                    .protectionDomain
                    .codeSource
                    .location
                    .toURI(),
            )
        assertTrue(fixturesLocation in classPath, "$fixturesLocation is on $classPath")
        assertTrue(coreLocation in classPath, "$coreLocation is on $classPath")
        val fixturesFirst: List<File> = listOf(fixturesLocation) + (classPath - fixturesLocation)
        URLClassLoader(
                fixturesFirst.map { it.toURI().toURL() }.toTypedArray(),
                ClassLoader.getPlatformClassLoader(),
            )
            .use { loader ->
                for ((subclassName, superclassName) in
                    listOf(
                        "io.airbyte.cdk.ssh.SshTunnelConfigErrorException" to
                            "io.airbyte.cdk.ConfigErrorException",
                        "io.airbyte.cdk.ssh.SshTunnelTransientErrorException" to
                            "io.airbyte.cdk.TransientErrorException",
                    )) {
                    val subclass: Class<*> = Class.forName(subclassName, true, loader)
                    assertEquals(loader, subclass.classLoader)
                    assertEquals(superclassName, subclass.superclass.name)
                }
                // The class that JdbcConnectionFactory asks for the tunnel of every connection.
                Class.forName("io.airbyte.cdk.ssh.SshTunnelManager", true, loader)
            }
    }
}
