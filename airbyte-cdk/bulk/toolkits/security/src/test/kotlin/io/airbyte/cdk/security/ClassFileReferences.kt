/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security

import java.io.ByteArrayInputStream
import java.io.DataInputStream

/**
 * What a compiled class refers to, read from the constant pool of its class file.
 *
 * Names are in the internal form of the JVM: `java/lang/System`.
 */
internal class ClassFileReferences
private constructor(
    /** Every class the class file names: its own, its super types, and the classes it uses. */
    val classes: Set<String>,
    /** Every method the class file calls, as owner and method name. */
    val methods: Set<Method>,
    /**
     * Every text constant: class names, type descriptors (also those of annotations and of the
     * Kotlin metadata), member names and string literals.
     */
    val texts: Set<String>,
) {
    data class Method(val owner: String, val name: String) {
        override fun toString(): String = "$owner.$name"
    }

    /** True when the class file calls [method]. */
    fun calls(method: Method): Boolean = method in methods

    /** True when the class file names [className] or one of its nested classes. */
    fun usesClass(className: String): Boolean = classes.any {
        it == className || it.startsWith("$className$")
    }

    /**
     * True when a text constant of the class file contains [packagePath], for example
     * `org/example/`: a class of that package or of a package below it is named, used in a
     * signature, or present as an annotation.
     */
    fun mentionsPackage(packagePath: String): Boolean {
        val prefix: String = packagePath.trimEnd('/') + "/"
        return texts.any { it.contains(prefix) }
    }

    companion object {
        private const val MAGIC: Int = 0xCAFEBABE.toInt()

        /** Reads the constant pool of the class file in [bytes]. */
        fun parse(bytes: ByteArray): ClassFileReferences {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == MAGIC) { "Not a class file" }
            input.readUnsignedShort() // minor version
            input.readUnsignedShort() // major version
            val count: Int = input.readUnsignedShort()
            val texts = HashMap<Int, String>()
            val classNameIndexes = HashMap<Int, Int>()
            val nameAndTypes = HashMap<Int, Int>()
            val methodReferences = ArrayList<Pair<Int, Int>>()
            var index = 1
            while (index < count) {
                when (val tag: Int = input.readUnsignedByte()) {
                    TAG_UTF8 -> texts[index] = input.readUTF()
                    TAG_INTEGER,
                    TAG_FLOAT -> input.skipBytes(4)
                    TAG_LONG,
                    TAG_DOUBLE -> {
                        input.skipBytes(8)
                        // A long or a double takes two entries of the pool.
                        index++
                    }
                    TAG_CLASS -> classNameIndexes[index] = input.readUnsignedShort()
                    TAG_STRING,
                    TAG_METHOD_TYPE,
                    TAG_MODULE,
                    TAG_PACKAGE -> input.skipBytes(2)
                    TAG_FIELD_REFERENCE -> input.skipBytes(4)
                    TAG_METHOD_REFERENCE,
                    TAG_INTERFACE_METHOD_REFERENCE ->
                        methodReferences += input.readUnsignedShort() to input.readUnsignedShort()
                    TAG_NAME_AND_TYPE -> {
                        nameAndTypes[index] = input.readUnsignedShort()
                        input.skipBytes(2)
                    }
                    TAG_METHOD_HANDLE -> input.skipBytes(3)
                    TAG_DYNAMIC,
                    TAG_INVOKE_DYNAMIC -> input.skipBytes(4)
                    else -> throw IllegalArgumentException("Unknown constant pool tag $tag")
                }
                index++
            }
            fun className(classIndex: Int): String =
                texts.getValue(classNameIndexes.getValue(classIndex))
            return ClassFileReferences(
                classes = classNameIndexes.keys.map { className(it) }.toSet(),
                methods =
                    methodReferences
                        .map { (classIndex, nameAndTypeIndex) ->
                            Method(
                                className(classIndex),
                                texts.getValue(nameAndTypes.getValue(nameAndTypeIndex)),
                            )
                        }
                        .toSet(),
                texts = texts.values.toSet(),
            )
        }

        private const val TAG_UTF8 = 1
        private const val TAG_INTEGER = 3
        private const val TAG_FLOAT = 4
        private const val TAG_LONG = 5
        private const val TAG_DOUBLE = 6
        private const val TAG_CLASS = 7
        private const val TAG_STRING = 8
        private const val TAG_FIELD_REFERENCE = 9
        private const val TAG_METHOD_REFERENCE = 10
        private const val TAG_INTERFACE_METHOD_REFERENCE = 11
        private const val TAG_NAME_AND_TYPE = 12
        private const val TAG_METHOD_HANDLE = 15
        private const val TAG_METHOD_TYPE = 16
        private const val TAG_DYNAMIC = 17
        private const val TAG_INVOKE_DYNAMIC = 18
        private const val TAG_MODULE = 19
        private const val TAG_PACKAGE = 20
    }
}
