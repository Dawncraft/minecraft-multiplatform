package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.JarRelocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class JarRelocatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `relocates class entries, bytecode references, string literals, and META-INF services`() {
        val depCw = ClassWriter(0).apply {
            visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "com/thirdparty/lib/Helper", null, "java/lang/Object", null)
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "ping", "()Ljava/lang/String;", null, null)?.apply {
                visitCode()
                visitLdcInsn("com.thirdparty.lib.Helper")
                visitInsn(Opcodes.ARETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            visitEnd()
        }

        val callerCw = ClassWriter(0).apply {
            visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "demo/PluginMain", null, "java/lang/Object", null)
            visitAnnotation("Lkotlin/Metadata;", true)?.apply {
                visitArray("d1")?.apply {
                    visit(null, "\u0000\u0001com/thirdparty/lib/MustStayBinary")
                    visitEnd()
                }
                visitArray("d2")?.apply {
                    visit(null, "com/thirdparty/lib/Helper")
                    visit(null, "Lcom/thirdparty/lib/Helper;")
                    visit(null, "(ILcom/thirdparty/lib/Helper;)Ljava/util/List<Lcom/thirdparty/lib/Helper;>;")
                    visit(null, "Load;untouched")
                    visitEnd()
                }
                visitEnd()
            }
            visitMethod(Opcodes.ACC_PUBLIC, "run", "()Ljava/lang/String;", null, null)?.apply {
                visitCode()
                visitMethodInsn(Opcodes.INVOKESTATIC, "com/thirdparty/lib/Helper", "ping", "()Ljava/lang/String;", false)
                visitInsn(Opcodes.ARETURN)
                visitMaxs(1, 1)
                visitEnd()
            }
            visitEnd()
        }

        val jar = tmp.newFile("plugin.jar")
        val helperBytes = depCw.toByteArray()
        ZipOutputStream(jar.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("com/thirdparty/lib/Helper.class"))
            zos.write(helperBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/versions/21/com/thirdparty/lib/Helper.class"))
            zos.write(helperBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("demo/PluginMain.class"))
            zos.write(callerCw.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/services/com.thirdparty.lib.Spi"))
            zos.write("com.thirdparty.lib.Helper\n".toByteArray())
            zos.closeEntry()
        }

        val extraSpiJar1 = tmp.newFile("extra1.jar")
        ZipOutputStream(extraSpiJar1.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/services/com.thirdparty.lib.Spi"))
            zos.write("com.thirdparty.lib.ImplA # comment\n".toByteArray())
            zos.closeEntry()
        }
        val extraSpiJar2 = tmp.newFile("extra2.jar")
        ZipOutputStream(extraSpiJar2.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/services/com.thirdparty.lib.Spi"))
            zos.write("com.thirdparty.lib.ImplB\ncom.thirdparty.lib.Helper\n".toByteArray())
            zos.closeEntry()
        }

        JarRelocator.relocateJar(
            jarFile = jar,
            relocations = mapOf("com.thirdparty.lib" to "demo.shaded.lib"),
            extraServiceJars = listOf(extraSpiJar1, extraSpiJar2),
        )

        ZipFile(jar).use { zf ->
            assertNull(zf.getEntry("com/thirdparty/lib/Helper.class"))
            assertNotNull(zf.getEntry("demo/shaded/lib/Helper.class"))
            assertNull(zf.getEntry("META-INF/versions/21/com/thirdparty/lib/Helper.class"))
            assertNotNull(zf.getEntry("META-INF/versions/21/demo/shaded/lib/Helper.class"))
            assertNull(zf.getEntry("META-INF/services/com.thirdparty.lib.Spi"))
            val spiEntry = zf.getEntry("META-INF/services/demo.shaded.lib.Spi")
            assertNotNull(spiEntry)
            assertEquals(
                listOf("demo.shaded.lib.Helper", "demo.shaded.lib.ImplA", "demo.shaded.lib.ImplB"),
                zf.getInputStream(spiEntry).bufferedReader().readLines().filter { it.isNotBlank() },
            )

            var invokedOwner: String? = null
            val d1Values = mutableListOf<String>()
            val d2Values = mutableListOf<String>()
            ClassReader(zf.getInputStream(zf.getEntry("demo/PluginMain.class")).readBytes()).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(descriptor: String?, visible: Boolean): AnnotationVisitor? {
                        if (descriptor != "Lkotlin/Metadata;") return null
                        return object : AnnotationVisitor(Opcodes.ASM9) {
                            override fun visitArray(name: String?): AnnotationVisitor =
                                object : AnnotationVisitor(Opcodes.ASM9) {
                                    override fun visit(itemName: String?, value: Any?) {
                                        if (name == "d1") d1Values += value as String
                                        if (name == "d2") d2Values += value as String
                                    }
                                }
                        }
                    }

                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                        object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitMethodInsn(opcode: Int, owner: String, mName: String, mDesc: String, isInterface: Boolean) {
                                invokedOwner = owner
                            }
                        }
                },
                0,
            )
            assertEquals("demo/shaded/lib/Helper", invokedOwner)
            assertEquals(listOf("\u0000\u0001com/thirdparty/lib/MustStayBinary"), d1Values)
            assertEquals(
                listOf(
                    "demo/shaded/lib/Helper",
                    "Ldemo/shaded/lib/Helper;",
                    "(ILdemo/shaded/lib/Helper;)Ljava/util/List<Ldemo/shaded/lib/Helper;>;",
                    "Load;untouched",
                ),
                d2Values,
            )

            var ldcValue: Any? = null
            ClassReader(zf.getInputStream(zf.getEntry("demo/shaded/lib/Helper.class")).readBytes()).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor =
                        object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitLdcInsn(value: Any?) {
                                ldcValue = value
                            }
                        }
                },
                0,
            )
            assertTrue(ldcValue == "demo.shaded.lib.Helper")
        }
    }
}
