/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.pem.PemCertificates
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.security.Security
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The compiled main classes of the module do not change JVM-wide state and do not start a process.
 * The test reads the constant pool of every class file, where each method and class that the code
 * refers to is named.
 */
class MainClassesBytecodeTest {

    @Test
    fun `main classes refer to no JVM-wide setter and to no process`() {
        val classes = classFiles(PemCertificates::class.java)
        val names = classes.map { it.first }
        for (expected in
            listOf(
                "PemCertificates.class",
                "PemPrivateKeys.class",
                "TrustMaterial.class",
                "ClientIdentity.class",
                "KeyStoreFile.class",
                "GeneratedSecret.class",
                "PrivateMaterialFiles.class",
            )) {
            assertTrue(expected in names, "$expected is not among the scanned classes")
        }

        val offenders = classes.flatMap { (name, bytes) ->
            forbidden(references(bytes)).map { "$name refers to $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the scan finds each forbidden reference`() {
        val probe = classFiles(ForbiddenReferences::class.java).single { it.first == PROBE_CLASS }
        assertEquals(
            (FORBIDDEN_MEMBERS + FORBIDDEN_CLASSES).sorted(),
            forbidden(references(probe.second)).sorted(),
        )
    }

    private fun forbidden(references: Set<String>): List<String> = references.filter {
        it in FORBIDDEN_MEMBERS || it in FORBIDDEN_CLASSES
    }

    /** The class files that were compiled together with [anchor], from a directory or a jar. */
    private fun classFiles(anchor: Class<*>): List<Pair<String, ByteArray>> {
        val location = Path.of(anchor.protectionDomain.codeSource.location.toURI())
        fun read(root: Path): List<Pair<String, ByteArray>> =
            Files.walk(root).use { paths ->
                paths
                    .filter { it.isRegularFile() && it.extension == "class" }
                    .map { it.fileName.toString() to Files.readAllBytes(it) }
                    .toList()
            }
        return if (Files.isDirectory(location)) {
            read(location)
        } else {
            FileSystems.newFileSystem(location).use { jar -> read(jar.getPath("/")) }
        }
    }

    /**
     * The classes (`java/lang/ProcessBuilder`) and the members (`java/lang/System.setProperty`)
     * that the constant pool of a class file names.
     */
    private fun references(classFile: ByteArray): Set<String> {
        val input = DataInputStream(ByteArrayInputStream(classFile))
        check(input.readInt() == CLASS_FILE_MAGIC) { "not a class file" }
        input.readUnsignedShort()
        input.readUnsignedShort()
        val count = input.readUnsignedShort()
        val text = HashMap<Int, String>()
        val classNames = HashMap<Int, Int>()
        val members = mutableListOf<Pair<Int, Int>>()
        val nameAndTypes = HashMap<Int, Int>()
        var index = 1
        while (index < count) {
            when (val tag = input.readUnsignedByte()) {
                TAG_UTF8 -> text[index] = input.readUTF()
                TAG_INTEGER,
                TAG_FLOAT -> input.skipBytes(4)
                TAG_LONG,
                TAG_DOUBLE -> {
                    input.skipBytes(8)
                    index++
                }
                TAG_CLASS -> classNames[index] = input.readUnsignedShort()
                TAG_STRING,
                TAG_METHOD_TYPE,
                TAG_MODULE,
                TAG_PACKAGE -> input.skipBytes(2)
                TAG_FIELD,
                TAG_METHOD,
                TAG_INTERFACE_METHOD ->
                    members += input.readUnsignedShort() to input.readUnsignedShort()
                TAG_NAME_AND_TYPE -> {
                    nameAndTypes[index] = input.readUnsignedShort()
                    input.skipBytes(2)
                }
                TAG_METHOD_HANDLE -> input.skipBytes(3)
                TAG_DYNAMIC,
                TAG_INVOKE_DYNAMIC -> input.skipBytes(4)
                else -> error("unknown constant pool tag $tag")
            }
            index++
        }
        fun className(classIndex: Int): String = text.getValue(classNames.getValue(classIndex))
        return classNames.keys.map(::className).toSet() +
            members.map { (owner, nameAndType) ->
                "${className(owner)}.${text.getValue(nameAndTypes.getValue(nameAndType))}"
            }
    }

    companion object {
        private const val PROBE_CLASS = "ForbiddenReferences.class"
        private const val CLASS_FILE_MAGIC = 0xCAFEBABE.toInt()
        private const val TAG_UTF8 = 1
        private const val TAG_INTEGER = 3
        private const val TAG_FLOAT = 4
        private const val TAG_LONG = 5
        private const val TAG_DOUBLE = 6
        private const val TAG_CLASS = 7
        private const val TAG_STRING = 8
        private const val TAG_FIELD = 9
        private const val TAG_METHOD = 10
        private const val TAG_INTERFACE_METHOD = 11
        private const val TAG_NAME_AND_TYPE = 12
        private const val TAG_METHOD_HANDLE = 15
        private const val TAG_METHOD_TYPE = 16
        private const val TAG_DYNAMIC = 17
        private const val TAG_INVOKE_DYNAMIC = 18
        private const val TAG_MODULE = 19
        private const val TAG_PACKAGE = 20

        private val FORBIDDEN_MEMBERS =
            setOf(
                "java/lang/System.setProperty",
                "java/lang/System.setProperties",
                "java/lang/System.clearProperty",
                "java/security/Security.addProvider",
                "java/security/Security.insertProviderAt",
                "java/security/Security.removeProvider",
                "java/security/Security.setProperty",
                "java/lang/Runtime.exec",
                "java/io/File.deleteOnExit",
                "javax/net/ssl/SSLContext.setDefault",
                "javax/net/ssl/HttpsURLConnection.setDefaultSSLSocketFactory",
                "javax/net/ssl/HttpsURLConnection.setDefaultHostnameVerifier",
            )
        private val FORBIDDEN_CLASSES = setOf("java/lang/ProcessBuilder", "java/lang/Process")
    }
}

/** Never called. It gives the scan a class file with every reference that it has to find. */
@Suppress("unused")
object ForbiddenReferences {
    fun neverCalled(provider: java.security.Provider, context: SSLContext, file: File) {
        System.setProperty("name", "value")
        System.setProperties(System.getProperties())
        System.clearProperty("name")
        Security.addProvider(provider)
        Security.insertProviderAt(provider, 1)
        Security.removeProvider(provider.name)
        Security.setProperty("name", "value")
        val process: Process = Runtime.getRuntime().exec(arrayOf("name"))
        process.destroy()
        ProcessBuilder("name").command()
        file.deleteOnExit()
        SSLContext.setDefault(context)
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> false }
    }
}
