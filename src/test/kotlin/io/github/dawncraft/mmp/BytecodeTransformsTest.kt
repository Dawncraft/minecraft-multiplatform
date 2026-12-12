package io.github.dawncraft.mmp

import io.github.dawncraft.mmp.internal.AccessTransformerParser
import io.github.dawncraft.mmp.internal.AccessWidenerParser
import io.github.dawncraft.mmp.internal.AwToAtTranslator
import io.github.dawncraft.mmp.internal.InterfaceInjectionParser
import io.github.dawncraft.mmp.internal.JarBytecodeTransformer
import io.github.dawncraft.mmp.internal.MixinSupport
import io.github.dawncraft.mmp.internal.ResourceAugmenter
import io.github.dawncraft.mmp.internal.UpstreamAccessScanner
import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class BytecodeTransformsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `parses accessWidener and translates to AT with mutable-only widening to public-f`() {
        val aw = """
            accessWidener v2 official
            # class, field, method
            accessible class net/minecraft/client/Minecraft
            extendable class net/minecraft/world/level/block/Block
            accessible field net/minecraft/world/level/block/Block defaultBlockState Lnet/minecraft/world/level/block/state/BlockState;
            mutable field net/minecraft/world/level/block/Block CACHE_SIZE I
            transitive-accessible method net/minecraft/world/entity/LivingEntity getJumpPower ()F
            extendable method net/minecraft/world/entity/LivingEntity getJumpPower ()F
        """.trimIndent()

        val spec = AccessWidenerParser.parse(aw, "test.accesswidener")
        val at = AwToAtTranslator.toAccessTransformer(spec)
        val rendered = at.toAtText()

        assertTrue(rendered.contains("public net.minecraft.client.Minecraft"))
        assertTrue(rendered.contains("public-f net.minecraft.world.level.block.Block\n"))
        assertTrue(rendered.contains("public-f net.minecraft.world.entity.LivingEntity\n"))
        assertTrue(rendered.contains("public net.minecraft.world.level.block.Block defaultBlockState"))
        assertTrue(rendered.contains("public-f net.minecraft.world.level.block.Block CACHE_SIZE"))
        assertTrue(rendered.contains("public-f net.minecraft.world.entity.LivingEntity getJumpPower()F"))

        val transOnly = spec.toTransitiveOnly()
        assertEquals(1, transOnly.methods.size)
        assertTrue(transOnly.classes.isEmpty())
    }

    @Test
    fun `parses classTweaker inject-interface and merges with NeoForge interfaces json`() {
        val ct = """
            classTweaker v1 official
            inject-interface net/minecraft/world/level/block/Block demo/MyBlockExt
            transitive-inject-interface net/minecraft/world/level/block/Block demo/OtherExt
        """.trimIndent()

        val spec = AccessWidenerParser.parse(ct, "test.classtweaker")
        val neoJson = """{"net.minecraft.world.level.block.Block": "demo.NeoExt"}"""
        val merged = InterfaceInjectionParser.merge(
            listOf(spec.injectedInterfaces, InterfaceInjectionParser.parseNeoForgeJson(neoJson, "interfaces.json"))
        )
        assertEquals(
            listOf("demo/MyBlockExt", "demo/OtherExt", "demo/NeoExt"),
            merged["net/minecraft/world/level/block/Block"],
        )
        assertEquals(listOf("demo/OtherExt"), spec.toTransitiveOnly().injectedInterfaces["net/minecraft/world/level/block/Block"])
    }

    @Test
    fun `rejects intermediary namespace and inject-interface under accessWidener header`() {
        try {
            AccessWidenerParser.parse("accessWidener v2 intermediary\naccessible class a/B\n")
            fail("expected GradleException for intermediary namespace")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("official"))
        }

        try {
            AccessWidenerParser.parse("accessWidener v2 official\ninject-interface a/B c/D\n")
            fail("expected GradleException for inject-interface in accessWidener")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("classTweaker"))
        }
    }

    @Test
    fun `ASM classTweaker widens class, field, method, fixes invokespecial, and injects interface`() {
        val inputJar = buildSampleJar()
        val outJar = tmp.newFile("widened.jar")
        val spec = AccessWidenerParser.parse(
            """
            classTweaker v1 official
            extendable class demo/Target
            accessible class demo/Target${'$'}Inner
            accessible field demo/Target secret I
            mutable field demo/Target secret I
            accessible method demo/Target helper ()V
            extendable method demo/Target overridable ()V
            inject-interface demo/Target demo/InjectedApi
            """.trimIndent()
        )

        JarBytecodeTransformer.applyClassTweaker(inputJar, outJar, spec)

        val inspected = inspectClass(outJar, "demo/Target")
        assertTrue((inspected.classAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((inspected.classAccess and Opcodes.ACC_FINAL) == 0)
        assertTrue("demo/InjectedApi" in inspected.interfaces)
        assertTrue((inspected.innerAccess["demo/Target\$Inner"]!! and Opcodes.ACC_PUBLIC) != 0)

        val fieldAccess = inspected.fields["secret"]!!
        assertTrue((fieldAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((fieldAccess and Opcodes.ACC_FINAL) == 0)

        // accessible on private non-static method becomes public final
        val helperAccess = inspected.methods["helper()V"]!!
        assertTrue((helperAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((helperAccess and Opcodes.ACC_FINAL) != 0)

        // extendable removes final and widens private -> protected
        val overridableAccess = inspected.methods["overridable()V"]!!
        assertTrue((overridableAccess and Opcodes.ACC_PROTECTED) != 0)
        assertTrue((overridableAccess and Opcodes.ACC_FINAL) == 0)

        // INVOKESPECIAL to widened private helper()V must become INVOKEVIRTUAL
        assertEquals(Opcodes.INVOKEVIRTUAL, inspected.callOpcodes["helper()V"])
    }

    @Test
    fun `ASM classTweaker and AT preserve valid modifiers on interfaces and imply extendable class`() {
        val inputJar = buildSampleJar()
        val outJar = tmp.newFile("iface-widened.jar")
        val spec = AccessWidenerParser.parse(
            """
            accessWidener v2 official
            accessible method demo/SampleIface privateHelper ()V
            extendable method demo/Target overridable ()V
            """.trimIndent()
        )
        JarBytecodeTransformer.applyClassTweaker(inputJar, outJar, spec)

        // extendable method alone must strip ACC_FINAL and add ACC_PUBLIC on owner class
        val targetInfo = inspectClass(outJar, "demo/Target")
        assertTrue((targetInfo.classAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((targetInfo.classAccess and Opcodes.ACC_FINAL) == 0)

        // interface widened private method must NEVER become ACC_FINAL, and INVOKESPECIAL must become INVOKEINTERFACE
        val ifaceInfo = inspectClass(outJar, "demo/SampleIface")
        val ifaceMethodAccess = ifaceInfo.methods["privateHelper()V"]!!
        assertTrue((ifaceMethodAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((ifaceMethodAccess and Opcodes.ACC_FINAL) == 0)
        assertEquals(Opcodes.INVOKEINTERFACE, ifaceInfo.callOpcodes["privateHelper()V"])

        val atOutJar = tmp.newFile("iface-at.jar")
        val atSpec = AccessTransformerParser.parse("public+f demo.SampleIface *()\nprotected demo.SampleIface *()\n")
        JarBytecodeTransformer.applyAccessTransformer(inputJar, atOutJar, atSpec)
        val ifaceAtInfo = inspectClass(atOutJar, "demo/SampleIface")
        val atMethodAccess = ifaceAtInfo.methods["privateHelper()V"]!!
        assertTrue((atMethodAccess and Opcodes.ACC_FINAL) == 0)
        assertTrue((atMethodAccess and Opcodes.ACC_PROTECTED) == 0)
    }

    @Test
    fun `ASM AccessTransformer supports wildcards and merges modifiers`() {
        val inputJar = buildSampleJar()
        val outJar = tmp.newFile("at.jar")
        val spec = AccessTransformerParser.parse(
            """
            public-f demo.Target
            public-f demo.Target *
            public-f demo.Target *()
            """.trimIndent()
        )

        JarBytecodeTransformer.applyAccessTransformer(inputJar, outJar, spec)

        val inspected = inspectClass(outJar, "demo/Target")
        assertTrue((inspected.classAccess and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((inspected.classAccess and Opcodes.ACC_FINAL) == 0)
        assertTrue((inspected.fields["secret"]!! and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((inspected.fields["secret"]!! and Opcodes.ACC_FINAL) == 0)
        assertTrue((inspected.methods["helper()V"]!! and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((inspected.methods["overridable()V"]!! and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((inspected.methods["overridable()V"]!! and Opcodes.ACC_FINAL) == 0)
        assertEquals(Opcodes.INVOKEVIRTUAL, inspected.callOpcodes["helper()V"])
    }

    @Test
    fun `ResourceAugmenter updates fabric mod json and neoforge toml idempotently`() {
        val fmj = tmp.newFile("fabric.mod.json")
        fmj.writeText("""{"schemaVersion":1,"id":"demo","jars":[{"file":"META-INF/jars/a.jar"}]}""")
        ResourceAugmenter.ensureFabricAccessWidener(fmj, "demo.classtweaker")
        ResourceAugmenter.ensureFabricJars(fmj, listOf("META-INF/jars/a.jar", "META-INF/jars/b.jar"))
        val fmjText = fmj.readText()
        assertTrue(fmjText.contains("\"accessWidener\": \"demo.classtweaker\""))
        assertTrue(fmjText.contains("META-INF/jars/b.jar"))
        assertEquals(1, Regex("META-INF/jars/a\\.jar").findAll(fmjText).count())

        val toml = tmp.newFile("neoforge.mods.toml")
        toml.writeText(
            """
            license = "MIT"
            issueTrackerURL = "https://example.com/issues#top"
            #[[accessTransformers]]
            #file = "META-INF/mmp-shared-at.cfg"
            [[mods]]
            modId = "demo"
            """.trimIndent() + "\n"
        )
        ResourceAugmenter.ensureNeoForgeAccessTransformers(toml, listOf("META-INF/mmp-shared-at.cfg"))
        ResourceAugmenter.ensureNeoForgeAccessTransformers(toml, listOf("META-INF/mmp-shared-at.cfg", "META-INF/extra.cfg"))
        val tomlText = toml.readText()
        // 1 commented line + 1 active appended entry = 2 occurrences total (proving commented entry didn't block injection)
        assertEquals(2, Regex("mmp-shared-at\\.cfg").findAll(tomlText).count())
        assertEquals(1, Regex("extra\\.cfg").findAll(tomlText).count())
        assertTrue(tomlText.contains("https://example.com/issues#top"))
        assertFalse(tomlText.isBlank())
    }

    @Test
    fun `UpstreamAccessScanner extracts transitive Fabric AW and FML AT from dependency jars`() {
        val libJar = tmp.newFile("upstream-lib.jar")
        ZipOutputStream(libJar.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("fabric.mod.json"))
            zos.write("""{"schemaVersion":1,"id":"up","accessWidener":"up.accesswidener"}""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("up.accesswidener"))
            zos.write(
                """
                accessWidener v2 official
                accessible field net/minecraft/world/level/block/Block nonTransitive I
                transitive-accessible field net/minecraft/world/level/block/Block defaultBlockState Lnet/minecraft/world/level/block/state/BlockState;
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/neoforge.mods.toml"))
            zos.write("[[accessTransformers]]\nfile = \"META-INF/custom-at.cfg\"\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("META-INF/custom-at.cfg"))
            zos.write("public net.minecraft.world.level.block.Block defaultBlockState\n".toByteArray())
            zos.closeEntry()
        }

        val fabricTrans = UpstreamAccessScanner.scanFabricTransitive(listOf(libJar))
        assertEquals(1, fabricTrans.fields.size)
        assertTrue(fabricTrans.fields.keys.any { it.name == "defaultBlockState" })

        val fmlAt = UpstreamAccessScanner.scanFmlAccessTransformers(listOf(libJar))
        assertTrue(fmlAt.toAtText().contains("public net.minecraft.world.level.block.Block defaultBlockState"))

        val fakeMixin = tmp.newFile("sponge-mixin-0.17.5.jar")
        val fakeExtras = tmp.newFile("mixinextras-neoforge-0.5.5.jar")
        assertEquals(fakeMixin, MixinSupport.findMixinAgentJar(listOf(fakeExtras, fakeMixin)))
    }

    private fun buildSampleJar(): File {
        val cw = ClassWriter(0)
        cw.visit(Opcodes.V25, Opcodes.ACC_FINAL, "demo/Target", null, "java/lang/Object", null)
        cw.visitInnerClass("demo/Target\$Inner", "demo/Target", "Inner", Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC)
        cw.visitField(Opcodes.ACC_PRIVATE or Opcodes.ACC_FINAL, "secret", "I", null, 42)?.visitEnd()
        cw.visitMethod(Opcodes.ACC_PRIVATE, "helper", "()V", null, null)?.apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 1)
            visitEnd()
        }
        cw.visitMethod(Opcodes.ACC_PRIVATE or Opcodes.ACC_FINAL, "overridable", "()V", null, null)?.apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 1)
            visitEnd()
        }
        cw.visitMethod(Opcodes.ACC_PUBLIC, "caller", "()V", null, null)?.apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "demo/Target", "helper", "()V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        cw.visitEnd()

        val ifaceCw = ClassWriter(0)
        ifaceCw.visit(Opcodes.V25, Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE, "demo/SampleIface", null, "java/lang/Object", null)
        ifaceCw.visitMethod(Opcodes.ACC_PRIVATE, "privateHelper", "()V", null, null)?.apply {
            visitCode()
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 1)
            visitEnd()
        }
        ifaceCw.visitMethod(Opcodes.ACC_PUBLIC, "defaultCaller", "()V", null, null)?.apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "demo/SampleIface", "privateHelper", "()V", true)
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        ifaceCw.visitEnd()

        val jar = tmp.newFile("sample.jar")
        ZipOutputStream(jar.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("demo/Target.class"))
            zos.write(cw.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("demo/SampleIface.class"))
            zos.write(ifaceCw.toByteArray())
            zos.closeEntry()
        }
        return jar
    }

    private data class ClassInspection(
        var classAccess: Int = 0,
        var interfaces: List<String> = emptyList(),
        val innerAccess: MutableMap<String, Int> = mutableMapOf(),
        val fields: MutableMap<String, Int> = mutableMapOf(),
        val methods: MutableMap<String, Int> = mutableMapOf(),
        val callOpcodes: MutableMap<String, Int> = mutableMapOf(),
    )

    private fun inspectClass(jar: File, internalName: String): ClassInspection {
        val info = ClassInspection()
        ZipFile(jar).use { zf ->
            val bytes = zf.getInputStream(zf.getEntry("$internalName.class")).readBytes()
            ClassReader(bytes).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visit(
                        version: Int,
                        access: Int,
                        name: String,
                        signature: String?,
                        superName: String?,
                        interfaces: Array<out String>?,
                    ) {
                        info.classAccess = access
                        info.interfaces = interfaces?.toList().orEmpty()
                    }

                    override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
                        info.innerAccess[name] = access
                    }

                    override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                        info.fields[name] = access
                        return null
                    }

                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
                        info.methods["$name$descriptor"] = access
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitMethodInsn(opcode: Int, owner: String, mName: String, mDesc: String, isInterface: Boolean) {
                                info.callOpcodes["$mName$mDesc"] = opcode
                            }
                        }
                    }
                },
                0,
            )
        }
        return info
    }
}
