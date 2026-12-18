/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import io.airbyte.cdk.ssh.SshTunnelMethodConfiguration
import jakarta.inject.Named
import java.io.File
import java.security.Provider
import java.security.Security
import java.util.Properties
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/*
 * Classes that do what the code of the module must not do. Nothing calls them: the tests of the
 * module rules read their class files to show that each rule finds what it looks for.
 */

internal class SystemPropertySubject {
    fun run() {
        System.setProperty("io.airbyte.cdk.security.test", "value")
        System.setProperties(Properties())
        System.clearProperty("io.airbyte.cdk.security.test")
    }
}

/** Changes system properties through the object that holds them. */
internal class SystemPropertiesObjectSubject {
    fun run() {
        System.getProperties().setProperty("io.airbyte.cdk.security.test", "value")
        System.getProperties()["io.airbyte.cdk.security.test"] = "value"
    }
}

/** Replaces the standard streams of the JVM. */
internal class StandardStreamsSubject {
    fun run() {
        System.setOut(System.out)
        System.setErr(System.err)
        System.setIn(System.`in`)
    }
}

internal class SecurityProviderSubject {
    fun run(provider: Provider) {
        Security.addProvider(provider)
        Security.insertProviderAt(provider, 1)
        Security.removeProvider(provider.name)
        Security.setProperty("io.airbyte.cdk.security.test", "value")
    }
}

internal class TlsDefaultsSubject {
    fun run(context: SSLContext) {
        SSLContext.setDefault(context)
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> false }
    }
}

internal class ProcessSubject {
    fun run() {
        ProcessBuilder("true").command()
        val process: Process = Runtime.getRuntime().exec(arrayOf("true"))
        process.destroy()
    }
}

internal class ExitHookSubject {
    fun run(file: File) {
        file.deleteOnExit()
    }
}

internal class SshSubject {
    fun run(method: SshTunnelMethodConfiguration?): Boolean = method == null
}

internal class SshClientSubject {
    fun run(client: org.apache.sshd.client.SshClient?): Boolean = client == null
}

internal class InjectionSubject(@param:Named("subject") val value: String)

/** A class that none of the rules applies to. */
internal class PlainSubject {
    fun run(file: File): String =
        System.getProperty("java.version") +
            Runtime.getRuntime().availableProcessors() +
            Security.getProperty("securerandom.source") +
            file.name
}

/** The class file of [type], as the compiler wrote it. */
internal fun classFileOf(type: Class<*>): OutputFile {
    val name: String = type.name.replace('.', '/') + ".class"
    val bytes: ByteArray =
        type.classLoader.getResourceAsStream(name)?.use { it.readBytes() }
            ?: throw IllegalStateException("$name is not on the class path")
    return OutputFile(name, bytes)
}
