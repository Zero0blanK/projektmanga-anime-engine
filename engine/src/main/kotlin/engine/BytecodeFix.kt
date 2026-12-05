package engine

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.streams.asSequence

private const val ORIGINAL_SDF = "java/text/SimpleDateFormat"
private const val REPLACED_SDF = "xyz/nulldev/androidcompat/replace/java/text/SimpleDateFormat"

/**
 * Rewrites all `java/text/SimpleDateFormat` references — including `StackMapTable` frames,
 * method/field instructions, array types, `ldc` class constants, and `invokedynamic`
 * descriptors — to `xyz/nulldev/androidcompat/replace/java/text/SimpleDateFormat`.
 *
 * `BytecodeEditor.fixAndroidClasses` in Suwayomi rewrites instructions/fields/methods using
 * `ClassWriter(cr, 0)`, leaving `StackMapTable` frames un-rewritten (which triggers `VerifyError`
 * at branch targets and exception handlers on JDK 21), and `PackageTools.dex2jar` skips
 * `BytecodeEditor` altogether whenever dex2jar records a non-fatal method exception.
 * Running this idempotent pass makes the converted jar self-consistent in both cases.
 */
fun fixConvertedJarBytecode(jarFile: Path) {
    FileSystems.newFileSystem(jarFile, null as ClassLoader?).use { fs ->
        Files
            .walk(fs.getPath("/"))
            .asSequence()
            .filter { !Files.isDirectory(it) && it.toString().endsWith(".class") }
            .forEach { classPath ->
                val raw = Files.readAllBytes(classPath)
                if (!isClassFile(raw)) return@forEach
                val fixed = repairClassBytecode(raw) ?: return@forEach
                Files.write(
                    classPath,
                    fixed,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
            }
    }
}

internal fun repairClassBytecode(bytes: ByteArray): ByteArray? {
    // Fast path: skip classes that don't mention SimpleDateFormat at all.
    if (!containsAscii(bytes, ORIGINAL_SDF)) return null

    var modified = false

    fun rewriteExact(value: String?): String? {
        if (value == ORIGINAL_SDF) {
            modified = true
            return REPLACED_SDF
        }
        return value
    }

    fun rewriteEmbedded(value: String?): String? {
        if (value == null || !value.contains(ORIGINAL_SDF)) return value
        // Avoid double-prefixing if already rewritten.
        val replaced =
            value
                .replace(REPLACED_SDF, "\u0000SDF\u0000")
                .replace(ORIGINAL_SDF, REPLACED_SDF)
                .replace("\u0000SDF\u0000", REPLACED_SDF)
        if (replaced != value) modified = true
        return replaced
    }

    fun rewriteFrameArray(
        count: Int,
        entries: Array<out Any?>?,
    ): Array<Any?>? {
        if (entries == null || count <= 0) return null
        var changed = false
        val copy = Array<Any?>(entries.size) { index ->
            val item = entries[index]
            if (index < count && item is String) {
                val next =
                    if (item == ORIGINAL_SDF) {
                        REPLACED_SDF
                    } else if (item.contains(ORIGINAL_SDF)) {
                        rewriteEmbedded(item)
                    } else {
                        item
                    }
                if (next != item) changed = true
                next
            } else {
                item
            }
        }
        if (changed) modified = true
        return if (changed) copy else null
    }

    fun rewriteConstant(value: Any?): Any? =
        when (value) {
            is Type -> {
                val next = rewriteEmbedded(value.descriptor)
                if (next != null && next != value.descriptor) Type.getType(next) else value
            }
            is Handle -> {
                val nextOwner = rewriteExact(value.owner) ?: value.owner
                val nextDesc = rewriteEmbedded(value.desc) ?: value.desc
                if (nextOwner != value.owner || nextDesc != value.desc) {
                    Handle(value.tag, nextOwner, value.name, nextDesc, value.isInterface)
                } else {
                    value
                }
            }
            else -> value
        }

    val cr = ClassReader(bytes)
    // Do not pass `cr` to ClassWriter so ASM never short-circuits copying original StackMapTable bytes.
    val cw = ClassWriter(0)
    cr.accept(
        object : ClassVisitor(Opcodes.ASM9, cw) {
            override fun visit(
                version: Int,
                access: Int,
                name: String?,
                signature: String?,
                superName: String?,
                interfaces: Array<out String>?,
            ) {
                super.visit(
                    version,
                    access,
                    name,
                    rewriteEmbedded(signature),
                    rewriteExact(superName),
                    interfaces,
                )
            }

            override fun visitField(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                value: Any?,
            ) = super.visitField(
                access,
                name,
                rewriteEmbedded(descriptor),
                rewriteEmbedded(signature),
                value,
            )

            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?,
            ): MethodVisitor {
                val mv =
                    super.visitMethod(
                        access,
                        name,
                        rewriteEmbedded(descriptor),
                        rewriteEmbedded(signature),
                        exceptions,
                    )
                return object : MethodVisitor(Opcodes.ASM9, mv) {
                    override fun visitFrame(
                        type: Int,
                        numLocal: Int,
                        local: Array<out Any?>?,
                        numStack: Int,
                        stack: Array<out Any?>?,
                    ) {
                        val nextLocal = rewriteFrameArray(numLocal, local) ?: local
                        val nextStack = rewriteFrameArray(numStack, stack) ?: stack
                        super.visitFrame(type, numLocal, nextLocal, numStack, nextStack)
                    }

                    override fun visitTypeInsn(
                        opcode: Int,
                        type: String?,
                    ) {
                        super.visitTypeInsn(opcode, rewriteEmbedded(type))
                    }

                    override fun visitMethodInsn(
                        opcode: Int,
                        owner: String?,
                        name: String?,
                        descriptor: String?,
                        isInterface: Boolean,
                    ) {
                        super.visitMethodInsn(
                            opcode,
                            rewriteEmbedded(owner),
                            name,
                            rewriteEmbedded(descriptor),
                            isInterface,
                        )
                    }

                    override fun visitFieldInsn(
                        opcode: Int,
                        owner: String?,
                        name: String?,
                        descriptor: String?,
                    ) {
                        super.visitFieldInsn(
                            opcode,
                            rewriteEmbedded(owner),
                            name,
                            rewriteEmbedded(descriptor),
                        )
                    }

                    override fun visitMultiANewArrayInsn(
                        descriptor: String?,
                        numDimensions: Int,
                    ) {
                        super.visitMultiANewArrayInsn(rewriteEmbedded(descriptor), numDimensions)
                    }

                    override fun visitLdcInsn(value: Any?) {
                        super.visitLdcInsn(rewriteConstant(value))
                    }

                    override fun visitInvokeDynamicInsn(
                        name: String?,
                        descriptor: String?,
                        bootstrapMethodHandle: Handle?,
                        vararg bootstrapMethodArguments: Any?,
                    ) {
                        val nextDesc = rewriteEmbedded(descriptor)
                        val nextArgs = Array<Any?>(bootstrapMethodArguments.size) { i -> rewriteConstant(bootstrapMethodArguments[i]) }
                        super.visitInvokeDynamicInsn(name, nextDesc, bootstrapMethodHandle, *nextArgs)
                    }

                    override fun visitLocalVariable(
                        name: String?,
                        descriptor: String?,
                        signature: String?,
                        start: Label?,
                        end: Label?,
                        index: Int,
                    ) {
                        super.visitLocalVariable(
                            name,
                            rewriteEmbedded(descriptor),
                            rewriteEmbedded(signature),
                            start,
                            end,
                            index,
                        )
                    }
                }
            }
        },
        0,
    )

    return if (modified) cw.toByteArray() else null
}

private fun isClassFile(bytes: ByteArray): Boolean =
    bytes.size >= 4 &&
        bytes[0] == 0xCA.toByte() &&
        bytes[1] == 0xFE.toByte() &&
        bytes[2] == 0xBA.toByte() &&
        bytes[3] == 0xBE.toByte()

private fun containsAscii(
    haystack: ByteArray,
    needle: String,
): Boolean {
    val target = needle.toByteArray(Charsets.US_ASCII)
    if (target.isEmpty() || haystack.size < target.size) return false
    outer@ for (i in 0..(haystack.size - target.size)) {
        for (j in target.indices) {
            if (haystack[i + j] != target[j]) continue@outer
        }
        return true
    }
    return false
}
