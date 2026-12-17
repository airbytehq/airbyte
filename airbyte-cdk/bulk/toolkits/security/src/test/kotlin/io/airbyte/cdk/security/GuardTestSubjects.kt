/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import jakarta.inject.Named
import java.security.Provider
import java.security.Security

/*
 * Classes that do what the main code of the module must not do. Nothing calls them: the tests of
 * the module rules read their class files to show that each rule finds what it looks for.
 */

internal class SystemPropertySubject {
    fun run() {
        System.setProperty("io.airbyte.cdk.security.test", "value")
    }
}

internal class SecurityProviderSubject {
    fun run(provider: Provider) {
        Security.addProvider(provider)
        Security.insertProviderAt(provider, 1)
    }
}

internal class ProcessSubject {
    fun run(): List<Any> =
        listOf(ProcessBuilder("true"), Runtime.getRuntime().exec(arrayOf("true")))
}

internal class SshSubject {
    fun run(method: SshTunnelMethodConfiguration?): Boolean = method == null
}

internal class InjectionSubject(@param:Named("subject") val value: String)

/** A class that none of the rules applies to. */
internal class PlainSubject {
    fun run(): String =
        System.getProperty("java.version") + Runtime.getRuntime().availableProcessors()
}

/** The class file of [type], as the compiler wrote it. */
internal fun classFileOf(type: Class<*>): OutputFile {
    val name: String = type.name.replace('.', '/') + ".class"
    val bytes: ByteArray =
        type.classLoader.getResourceAsStream(name)?.use { it.readBytes() }
            ?: throw IllegalStateException("$name is not on the class path")
    return OutputFile(name, bytes)
}
