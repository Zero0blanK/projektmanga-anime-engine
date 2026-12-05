package engine

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import suwayomi.tachidesk.manga.impl.util.BytecodeEditor
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BytecodeFixTest {
    /**
     * Generates a class with a `java.text.SimpleDateFormat` local variable live across a
     * `try/catch` exception handler — the exact pattern that triggers JDK 21 `VerifyError`
     * after Suwayomi's `BytecodeEditor.fixAndroidClasses` rewrites instructions without
     * updating `StackMapTable` frames.
     */
    private fun generateSimpleDateFormatTryCatchClass(className: String): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)

        // Default constructor
        cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }

        // public long parseDate(String input)
        cw.visitMethod(Opcodes.ACC_PUBLIC, "parseDate", "(Ljava/lang/String;)J", null, null).apply {
            visitCode()
            val tryStart = Label()
            val tryEnd = Label()
            val catchHandler = Label()
            visitTryCatchBlock(tryStart, tryEnd, catchHandler, "java/lang/Exception")

            // SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");
            visitTypeInsn(Opcodes.NEW, "java/text/SimpleDateFormat")
            visitInsn(Opcodes.DUP)
            visitLdcInsn("yyyy-MM-dd")
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/text/SimpleDateFormat", "<init>", "(Ljava/lang/String;)V", false)
            visitVarInsn(Opcodes.ASTORE, 2)

            visitLabel(tryStart)
            visitVarInsn(Opcodes.ALOAD, 2)
            visitVarInsn(Opcodes.ALOAD, 1)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/text/SimpleDateFormat", "parse", "(Ljava/lang/String;)Ljava/util/Date;", false)
            visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/Date", "getTime", "()J", false)
            visitLabel(tryEnd)
            visitInsn(Opcodes.LRETURN)

            // Catch block references `sdf` again so local[2] stays typed as SimpleDateFormat in StackMapTable!
            visitLabel(catchHandler)
            visitInsn(Opcodes.POP)
            visitVarInsn(Opcodes.ALOAD, 2)
            visitInsn(Opcodes.POP)
            visitLdcInsn(-1L)
            visitInsn(Opcodes.LRETURN)

            visitMaxs(0, 0)
            visitEnd()
        }

        cw.visitEnd()
        return cw.toByteArray()
    }

    @Test
    fun `repairs SimpleDateFormat StackMapTable frames after BytecodeEditor so JDK 21 verification passes`() {
        val className = "SyntheticDateParser"
        val jar = Files.createTempFile("sdf-verify-", ".jar")
        try {
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry("$className.class"))
                out.write(generateSimpleDateFormatTryCatchClass(className))
                out.closeEntry()
            }

            // Step 1: Reproduce the exact upstream BytecodeEditor bug -> VerifyError on JDK 21.
            BytecodeEditor.fixAndroidClasses(jar)
            URLClassLoader(arrayOf(jar.toUri().toURL()), javaClass.classLoader).use { loader ->
                assertFailsWith<VerifyError> {
                    Class.forName(className, true, loader).getDeclaredConstructor().newInstance()
                }
            }

            // Step 2: Apply our StackMapTable repair -> loads, verifies, and parses cleanly!
            fixConvertedJarBytecode(jar)
            URLClassLoader(arrayOf(jar.toUri().toURL()), javaClass.classLoader).use { loader ->
                val fixedClass = Class.forName(className, true, loader)
                val instance = fixedClass.getDeclaredConstructor().newInstance()
                val parseDate = fixedClass.getMethod("parseDate", String::class.java)
                val valid = parseDate.invoke(instance, "2026-01-15") as Long
                val invalid = parseDate.invoke(instance, "not-a-date") as Long
                assertEquals(-1L, invalid)
                assert(valid > 0L)
            }
        } finally {
            jar.deleteIfExists()
        }
    }

    @Test
    fun `rewrites SimpleDateFormat standalone when BytecodeEditor was skipped by dex2jar`() {
        val className = "StandaloneDateParser"
        val jar = Files.createTempFile("sdf-standalone-", ".jar")
        try {
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(JarEntry("$className.class"))
                out.write(generateSimpleDateFormatTryCatchClass(className))
                out.closeEntry()
            }

            // Do NOT run BytecodeEditor first (simulates dex2jar skipping it on a partial exception).
            fixConvertedJarBytecode(jar)
            URLClassLoader(arrayOf(jar.toUri().toURL()), javaClass.classLoader).use { loader ->
                val fixedClass = Class.forName(className, true, loader)
                val instance = fixedClass.getDeclaredConstructor().newInstance()
                val parseDate = fixedClass.getMethod("parseDate", String::class.java)
                val valid = parseDate.invoke(instance, "2026-01-15") as Long
                val invalid = parseDate.invoke(instance, "not-a-date") as Long
                assertEquals(-1L, invalid)
                assert(valid > 0L)
            }
        } finally {
            jar.deleteIfExists()
        }
    }
}
