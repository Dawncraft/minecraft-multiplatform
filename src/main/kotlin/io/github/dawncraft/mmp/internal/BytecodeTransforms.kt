package io.github.dawncraft.mmp.internal

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.gradle.api.GradleException
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal fun stripTomlComments(toml: String): String =
    toml.lineSequence().joinToString("\n") { line ->
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\' && inDouble && i + 1 < line.length) {
                i += 2
                continue
            }
            if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '"' && !inSingle) inDouble = !inDouble
            else if (c == '#' && !inSingle && !inDouble) return@joinToString line.substring(0, i)
            i++
        }
        line
    }

private fun expandDirtyClasses(owners: Iterable<String>): Set<String> {
    val out = LinkedHashSet<String>()
    for (internalName in owners) {
        out += internalName
        var idx = internalName.lastIndexOf('$')
        while (idx > 0) {
            out += internalName.substring(0, idx)
            idx = internalName.lastIndexOf('$', idx - 1)
        }
    }
    return out
}

internal fun mergeStringListMaps(maps: Iterable<Map<String, List<String>>>): Map<String, List<String>> {
    val out = LinkedHashMap<String, LinkedHashSet<String>>()
    for (m in maps) {
        m.forEach { (k, v) -> out.getOrPut(k, ::LinkedHashSet).addAll(v) }
    }
    return out.mapValues { it.value.toList() }
}

internal enum class AtVisibility(val rank: Int, val keyword: String) {
    PRIVATE(0, "private"),
    DEFAULT(1, "default"),
    PROTECTED(2, "protected"),
    PUBLIC(3, "public");

    fun widenWith(other: AtVisibility): AtVisibility = if (other.rank > rank) other else this

    fun applyTo(access: Int): Int {
        val stripped = access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED or Opcodes.ACC_PRIVATE).inv()
        val existingRank = when {
            (access and Opcodes.ACC_PUBLIC) != 0 -> PUBLIC.rank
            (access and Opcodes.ACC_PROTECTED) != 0 -> PROTECTED.rank
            (access and Opcodes.ACC_PRIVATE) != 0 -> PRIVATE.rank
            else -> DEFAULT.rank
        }
        val effective = if (rank > existingRank) this else entries.first { it.rank == existingRank }
        val bit = when (effective) {
            PUBLIC -> Opcodes.ACC_PUBLIC
            PROTECTED -> Opcodes.ACC_PROTECTED
            DEFAULT -> 0
            PRIVATE -> Opcodes.ACC_PRIVATE
        }
        return stripped or bit
    }
}

internal enum class AtFinality(val suffix: String) {
    KEEP(""),
    ADD("+f"),
    REMOVE("-f");

    fun mergeWith(other: AtFinality): AtFinality = when {
        this == REMOVE || other == REMOVE -> REMOVE
        this == ADD || other == ADD -> ADD
        else -> KEEP
    }

    fun applyTo(access: Int): Int = when (this) {
        KEEP -> access
        ADD -> access or Opcodes.ACC_FINAL
        REMOVE -> access and Opcodes.ACC_FINAL.inv()
    }
}

internal data class AtModifier(val visibility: AtVisibility, val finality: AtFinality) {
    fun mergeWith(other: AtModifier): AtModifier =
        AtModifier(visibility.widenWith(other.visibility), finality.mergeWith(other.finality))

    fun applyTo(access: Int): Int = finality.applyTo(visibility.applyTo(access))

    fun render(): String = "${visibility.keyword}${finality.suffix}"
}

internal data class MemberKey(val owner: String, val name: String, val descriptor: String = "")

internal data class AccessTransformerSpec(
    val classes: Map<String, AtModifier> = emptyMap(),
    val fields: Map<MemberKey, AtModifier> = emptyMap(),
    val wildcardFields: Map<String, AtModifier> = emptyMap(),
    val methods: Map<MemberKey, AtModifier> = emptyMap(),
    val wildcardMethods: Map<String, AtModifier> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = classes.isEmpty() && fields.isEmpty() && wildcardFields.isEmpty() &&
            methods.isEmpty() && wildcardMethods.isEmpty()

    fun merge(other: AccessTransformerSpec): AccessTransformerSpec = AccessTransformerSpec(
        classes = mergeMaps(classes, other.classes),
        fields = mergeMaps(fields, other.fields),
        wildcardFields = mergeMaps(wildcardFields, other.wildcardFields),
        methods = mergeMaps(methods, other.methods),
        wildcardMethods = mergeMaps(wildcardMethods, other.wildcardMethods),
    )

    fun toAtText(): String = buildString {
        classes.toSortedMap().forEach { (owner, mod) ->
            append(mod.render()).append(' ').append(owner.replace('/', '.')).append('\n')
        }
        wildcardFields.toSortedMap().forEach { (owner, mod) ->
            append(mod.render()).append(' ').append(owner.replace('/', '.')).append(" *\n")
        }
        fields.entries.sortedWith(compareBy({ it.key.owner }, { it.key.name })).forEach { (key, mod) ->
            append(mod.render()).append(' ').append(key.owner.replace('/', '.')).append(' ').append(key.name).append('\n')
        }
        wildcardMethods.toSortedMap().forEach { (owner, mod) ->
            append(mod.render()).append(' ').append(owner.replace('/', '.')).append(" *()\n")
        }
        methods.entries.sortedWith(compareBy({ it.key.owner }, { it.key.name }, { it.key.descriptor })).forEach { (key, mod) ->
            append(mod.render()).append(' ').append(key.owner.replace('/', '.')).append(' ')
                .append(key.name).append(key.descriptor).append('\n')
        }
    }

    internal fun dirtyClasses(): Set<String> = expandDirtyClasses(
        classes.keys + wildcardFields.keys + wildcardMethods.keys +
            fields.keys.map { it.owner } + methods.keys.map { it.owner }
    )

    companion object {
        val EMPTY = AccessTransformerSpec()

        private fun <K> mergeMaps(a: Map<K, AtModifier>, b: Map<K, AtModifier>): Map<K, AtModifier> {
            val merged = LinkedHashMap(a)
            b.forEach { (k, v) -> merged[k] = merged[k]?.mergeWith(v) ?: v }
            return merged
        }
    }
}

internal enum class AwClassFlag { ACCESSIBLE, EXTENDABLE }
internal enum class AwFieldFlag { ACCESSIBLE, MUTABLE }
internal enum class AwMethodFlag { ACCESSIBLE, EXTENDABLE }

internal data class ClassTweakerSpec(
    val classes: Map<String, Set<AwClassFlag>> = emptyMap(),
    val fields: Map<MemberKey, Set<AwFieldFlag>> = emptyMap(),
    val methods: Map<MemberKey, Set<AwMethodFlag>> = emptyMap(),
    val injectedInterfaces: Map<String, List<String>> = emptyMap(),
    val transitiveClasses: Map<String, Set<AwClassFlag>> = emptyMap(),
    val transitiveFields: Map<MemberKey, Set<AwFieldFlag>> = emptyMap(),
    val transitiveMethods: Map<MemberKey, Set<AwMethodFlag>> = emptyMap(),
    val transitiveInterfaces: Map<String, List<String>> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = classes.isEmpty() && fields.isEmpty() && methods.isEmpty() && injectedInterfaces.isEmpty()

    val hasClassTweakerFeatures: Boolean
        get() = injectedInterfaces.isNotEmpty()

    fun merge(other: ClassTweakerSpec): ClassTweakerSpec = ClassTweakerSpec(
        classes = mergeSetMaps(classes, other.classes),
        fields = mergeSetMaps(fields, other.fields),
        methods = mergeSetMaps(methods, other.methods),
        injectedInterfaces = mergeStringListMaps(listOf(injectedInterfaces, other.injectedInterfaces)),
        transitiveClasses = mergeSetMaps(transitiveClasses, other.transitiveClasses),
        transitiveFields = mergeSetMaps(transitiveFields, other.transitiveFields),
        transitiveMethods = mergeSetMaps(transitiveMethods, other.transitiveMethods),
        transitiveInterfaces = mergeStringListMaps(listOf(transitiveInterfaces, other.transitiveInterfaces)),
    )

    fun toTransitiveOnly(): ClassTweakerSpec = ClassTweakerSpec(
        classes = transitiveClasses,
        fields = transitiveFields,
        methods = transitiveMethods,
        injectedInterfaces = transitiveInterfaces,
        transitiveClasses = transitiveClasses,
        transitiveFields = transitiveFields,
        transitiveMethods = transitiveMethods,
        transitiveInterfaces = transitiveInterfaces,
    )

    fun toAccessWidenerOrClassTweakerText(): String = buildString {
        if (hasClassTweakerFeatures) {
            append("classTweaker v1 official\n")
        } else {
            append("accessWidener v2 official\n")
        }
        classes.toSortedMap().forEach { (owner, flags) ->
            val trans = transitiveClasses[owner].orEmpty()
            flags.sortedBy { it.ordinal }.forEach { flag ->
                val prefix = if (flag in trans) "transitive-" else ""
                val kw = when (flag) {
                    AwClassFlag.ACCESSIBLE -> "accessible"
                    AwClassFlag.EXTENDABLE -> "extendable"
                }
                append("$prefix$kw class $owner\n")
            }
        }
        fields.entries.sortedWith(compareBy({ it.key.owner }, { it.key.name }, { it.key.descriptor })).forEach { (key, flags) ->
            val trans = transitiveFields[key].orEmpty()
            flags.sortedBy { it.ordinal }.forEach { flag ->
                val prefix = if (flag in trans) "transitive-" else ""
                val kw = when (flag) {
                    AwFieldFlag.ACCESSIBLE -> "accessible"
                    AwFieldFlag.MUTABLE -> "mutable"
                }
                append("$prefix$kw field ${key.owner} ${key.name} ${key.descriptor}\n")
            }
        }
        methods.entries.sortedWith(compareBy({ it.key.owner }, { it.key.name }, { it.key.descriptor })).forEach { (key, flags) ->
            val trans = transitiveMethods[key].orEmpty()
            flags.sortedBy { it.ordinal }.forEach { flag ->
                val prefix = if (flag in trans) "transitive-" else ""
                val kw = when (flag) {
                    AwMethodFlag.ACCESSIBLE -> "accessible"
                    AwMethodFlag.EXTENDABLE -> "extendable"
                }
                append("$prefix$kw method ${key.owner} ${key.name} ${key.descriptor}\n")
            }
        }
        injectedInterfaces.toSortedMap().forEach { (owner, ifaces) ->
            val trans = transitiveInterfaces[owner].orEmpty().toSet()
            ifaces.forEach { iface ->
                val prefix = if (iface in trans) "transitive-" else ""
                append("${prefix}inject-interface $owner $iface\n")
            }
        }
    }

    internal fun dirtyClasses(): Set<String> = expandDirtyClasses(
        classes.keys + injectedInterfaces.keys + fields.keys.map { it.owner } + methods.keys.map { it.owner }
    )

    companion object {
        val EMPTY = ClassTweakerSpec()

        private fun <K, V> mergeSetMaps(a: Map<K, Set<V>>, b: Map<K, Set<V>>): Map<K, Set<V>> {
            val out = LinkedHashMap<K, LinkedHashSet<V>>()
            a.forEach { (k, v) -> out.getOrPut(k, ::LinkedHashSet).addAll(v) }
            b.forEach { (k, v) -> out.getOrPut(k, ::LinkedHashSet).addAll(v) }
            return out
        }
    }
}

internal object AccessWidenerParser {

    private val ALLOWED_NAMESPACES = setOf("official", "named")

    fun parse(file: File): ClassTweakerSpec = parse(file.readText(), file.name)

    fun parse(content: String, sourceName: String = "<accessWidener>"): ClassTweakerSpec {
        val lines = content.removePrefix("\uFEFF").lines()
        val headerIdx = lines.indexOfFirst { stripComment(it).isNotEmpty() }
        if (headerIdx < 0) return ClassTweakerSpec.EMPTY

        val headerTokens = stripComment(lines[headerIdx]).split(Regex("\\s+"))
        if (headerTokens.size != 3) {
            throw GradleException(
                "$sourceName:${headerIdx + 1}: invalid header '${lines[headerIdx].trim()}' " +
                    "(expected 'accessWidener v2 official' or 'classTweaker v1 official')"
            )
        }
        val (kind, version, namespace) = headerTokens
        val isClassTweaker = when (kind) {
            "accessWidener" -> {
                if (version != "v1" && version != "v2") {
                    throw GradleException("$sourceName:${headerIdx + 1}: unsupported accessWidener version '$version'")
                }
                false
            }
            "classTweaker" -> {
                if (version != "v1") {
                    throw GradleException("$sourceName:${headerIdx + 1}: unsupported classTweaker version '$version'")
                }
                true
            }
            else -> throw GradleException("$sourceName:${headerIdx + 1}: unknown header kind '$kind'")
        }
        if (namespace !in ALLOWED_NAMESPACES) {
            throw GradleException(
                "$sourceName:${headerIdx + 1}: unsupported namespace '$namespace' — MMP (MC 26.1+) uses 'official'"
            )
        }

        val classes = LinkedHashMap<String, LinkedHashSet<AwClassFlag>>()
        val fields = LinkedHashMap<MemberKey, LinkedHashSet<AwFieldFlag>>()
        val methods = LinkedHashMap<MemberKey, LinkedHashSet<AwMethodFlag>>()
        val ifaces = LinkedHashMap<String, LinkedHashSet<String>>()
        val transClasses = LinkedHashMap<String, LinkedHashSet<AwClassFlag>>()
        val transFields = LinkedHashMap<MemberKey, LinkedHashSet<AwFieldFlag>>()
        val transMethods = LinkedHashMap<MemberKey, LinkedHashSet<AwMethodFlag>>()
        val transIfaces = LinkedHashMap<String, LinkedHashSet<String>>()

        for (i in (headerIdx + 1) until lines.size) {
            val cleaned = stripComment(lines[i])
            if (cleaned.isEmpty()) continue
            val parts = cleaned.split(Regex("\\s+"))
            val rawDirective = parts[0]
            val transitive = rawDirective.startsWith("transitive-")
            val directive = if (transitive) rawDirective.removePrefix("transitive-") else rawDirective

            if (directive == "inject-interface") {
                if (!isClassTweaker) {
                    throw GradleException("$sourceName:${i + 1}: 'inject-interface' requires 'classTweaker v1 official' header")
                }
                if (parts.size != 3) {
                    throw GradleException("$sourceName:${i + 1}: expected 'inject-interface <owner> <interface>'")
                }
                val owner = normalizeOwner(parts[1])
                val iface = parts[2].replace('.', '/')
                ifaces.getOrPut(owner, ::LinkedHashSet).add(iface)
                if (transitive) transIfaces.getOrPut(owner, ::LinkedHashSet).add(iface)
                continue
            }

            if (parts.size < 3) {
                throw GradleException("$sourceName:${i + 1}: malformed entry '$cleaned'")
            }
            val targetKind = parts[1]
            val owner = normalizeOwner(parts[2])

            when (targetKind) {
                "class" -> {
                    if (parts.size != 3) throw GradleException("$sourceName:${i + 1}: expected '<access> class <owner>'")
                    val flag = when (directive) {
                        "accessible" -> AwClassFlag.ACCESSIBLE
                        "extendable" -> AwClassFlag.EXTENDABLE
                        else -> throw GradleException("$sourceName:${i + 1}: invalid class directive '$rawDirective'")
                    }
                    classes.getOrPut(owner, ::LinkedHashSet).add(flag)
                    if (transitive) transClasses.getOrPut(owner, ::LinkedHashSet).add(flag)
                }
                "field" -> {
                    if (parts.size != 5) throw GradleException("$sourceName:${i + 1}: expected '<access> field <owner> <name> <desc>'")
                    val flag = when (directive) {
                        "accessible" -> AwFieldFlag.ACCESSIBLE
                        "mutable" -> AwFieldFlag.MUTABLE
                        else -> throw GradleException("$sourceName:${i + 1}: invalid field directive '$rawDirective'")
                    }
                    val key = MemberKey(owner, parts[3], parts[4])
                    fields.getOrPut(key, ::LinkedHashSet).add(flag)
                    if (transitive) transFields.getOrPut(key, ::LinkedHashSet).add(flag)
                }
                "method" -> {
                    if (parts.size != 5) throw GradleException("$sourceName:${i + 1}: expected '<access> method <owner> <name> <desc>'")
                    val flag = when (directive) {
                        "accessible" -> AwMethodFlag.ACCESSIBLE
                        "extendable" -> AwMethodFlag.EXTENDABLE
                        else -> throw GradleException("$sourceName:${i + 1}: invalid method directive '$rawDirective'")
                    }
                    val key = MemberKey(owner, parts[3], parts[4])
                    methods.getOrPut(key, ::LinkedHashSet).add(flag)
                    if (transitive) transMethods.getOrPut(key, ::LinkedHashSet).add(flag)
                }
                else -> throw GradleException("$sourceName:${i + 1}: unknown target '$targetKind' (expected class/field/method)")
            }
        }

        return ClassTweakerSpec(
            classes = classes,
            fields = fields,
            methods = methods,
            injectedInterfaces = ifaces.mapValues { it.value.toList() },
            transitiveClasses = transClasses,
            transitiveFields = transFields,
            transitiveMethods = transMethods,
            transitiveInterfaces = transIfaces.mapValues { it.value.toList() },
        )
    }

    private fun normalizeOwner(raw: String): String = raw.replace('.', '/')
    private fun stripComment(line: String): String = line.substringBefore('#').trim()
}

internal object AccessTransformerParser {

    fun parse(file: File): AccessTransformerSpec = parse(file.readText(), file.name)

    fun parse(content: String, sourceName: String = "<accesstransformer>"): AccessTransformerSpec {
        val classes = LinkedHashMap<String, AtModifier>()
        val fields = LinkedHashMap<MemberKey, AtModifier>()
        val wildcardFields = LinkedHashMap<String, AtModifier>()
        val methods = LinkedHashMap<MemberKey, AtModifier>()
        val wildcardMethods = LinkedHashMap<String, AtModifier>()

        content.removePrefix("\uFEFF").lines().forEachIndexed { idx, raw ->
            val cleaned = raw.substringBefore('#').trim()
            if (cleaned.isEmpty()) return@forEachIndexed
            val parts = cleaned.split(Regex("\\s+"))
            if (parts.size !in 2..3) {
                throw GradleException("$sourceName:${idx + 1}: malformed AT entry '$cleaned'")
            }
            val modifier = parseModifier(parts[0], sourceName, idx + 1)
            val owner = parts[1].replace('.', '/')

            if (parts.size == 2) {
                classes[owner] = classes[owner]?.mergeWith(modifier) ?: modifier
            } else {
                val member = parts[2]
                when {
                    member == "*" -> wildcardFields[owner] = wildcardFields[owner]?.mergeWith(modifier) ?: modifier
                    member == "*()" -> wildcardMethods[owner] = wildcardMethods[owner]?.mergeWith(modifier) ?: modifier
                    '(' in member -> {
                        val paren = member.indexOf('(')
                        val key = MemberKey(owner, member.substring(0, paren), member.substring(paren))
                        methods[key] = methods[key]?.mergeWith(modifier) ?: modifier
                    }
                    else -> {
                        val key = MemberKey(owner, member)
                        fields[key] = fields[key]?.mergeWith(modifier) ?: modifier
                    }
                }
            }
        }

        return AccessTransformerSpec(
            classes = classes,
            fields = fields,
            wildcardFields = wildcardFields,
            methods = methods,
            wildcardMethods = wildcardMethods,
        )
    }

    private fun parseModifier(raw: String, sourceName: String, line: Int): AtModifier {
        val (visPart, finality) = when {
            raw.endsWith("-f") -> raw.dropLast(2) to AtFinality.REMOVE
            raw.endsWith("+f") -> raw.dropLast(2) to AtFinality.ADD
            else -> raw to AtFinality.KEEP
        }
        val visibility = when (visPart) {
            "public" -> AtVisibility.PUBLIC
            "protected" -> AtVisibility.PROTECTED
            "default" -> AtVisibility.DEFAULT
            "private" -> AtVisibility.PRIVATE
            else -> throw GradleException("$sourceName:$line: unknown AT modifier '$raw'")
        }
        return AtModifier(visibility, finality)
    }
}

internal object AwToAtTranslator {

    fun toAccessTransformer(spec: ClassTweakerSpec): AccessTransformerSpec {
        val classes = LinkedHashMap<String, AtModifier>()
        val fields = LinkedHashMap<MemberKey, AtModifier>()
        val methods = LinkedHashMap<MemberKey, AtModifier>()

        spec.classes.forEach { (owner, flags) ->
            val finality = if (AwClassFlag.EXTENDABLE in flags) AtFinality.REMOVE else AtFinality.KEEP
            val mod = AtModifier(AtVisibility.PUBLIC, finality)
            classes[owner] = classes[owner]?.mergeWith(mod) ?: mod
        }

        spec.fields.forEach { (key, flags) ->
            val finality = if (AwFieldFlag.MUTABLE in flags) AtFinality.REMOVE else AtFinality.KEEP
            val mod = AtModifier(AtVisibility.PUBLIC, finality)
            val atKey = MemberKey(key.owner, key.name)
            fields[atKey] = fields[atKey]?.mergeWith(mod) ?: mod
        }

        spec.methods.forEach { (key, flags) ->
            val extendable = AwMethodFlag.EXTENDABLE in flags
            val finality = if (extendable) AtFinality.REMOVE else AtFinality.KEEP
            val mod = AtModifier(AtVisibility.PUBLIC, finality)
            methods[key] = methods[key]?.mergeWith(mod) ?: mod
            if (extendable) {
                val clsMod = AtModifier(AtVisibility.PUBLIC, AtFinality.REMOVE)
                classes[key.owner] = classes[key.owner]?.mergeWith(clsMod) ?: clsMod
            }
        }

        return AccessTransformerSpec(classes = classes, fields = fields, methods = methods)
    }
}

internal object InterfaceInjectionParser {

    fun parseNeoForgeJson(file: File): Map<String, List<String>> = parseNeoForgeJson(file.readText(), file.name)

    fun parseNeoForgeJson(content: String, sourceName: String = "<interfaces.json>"): Map<String, List<String>> {
        val root = try {
            JsonParser.parseString(content.removePrefix("\uFEFF")).asJsonObject
        } catch (e: Exception) {
            throw GradleException("$sourceName: invalid interface injection JSON: ${e.message}", e)
        }
        val out = LinkedHashMap<String, MutableList<String>>()
        for ((rawOwner, value) in root.entrySet()) {
            val owner = rawOwner.replace('.', '/')
            val target = out.getOrPut(owner, ::mutableListOf)
            when {
                value.isJsonPrimitive -> target += value.asString.replace('.', '/')
                value.isJsonArray -> value.asJsonArray.forEach { target += it.asString.replace('.', '/') }
                else -> throw GradleException("$sourceName: expected string or array for '$rawOwner'")
            }
        }
        return out.mapValues { it.value.distinct() }
    }

    fun merge(maps: List<Map<String, List<String>>>): Map<String, List<String>> = mergeStringListMaps(maps)
}

internal object ResourceAugmenter {

    /**
     * Sets or replaces the "accessWidener" field in a processed fabric.mod.json without touching user sources.
     */
    fun ensureFabricAccessWidener(fabricModJson: File, awResourcePath: String) {
        if (!fabricModJson.isFile) return
        val root = JsonParser.parseString(fabricModJson.readText()).asJsonObject
        if (root.get("accessWidener")?.asString == awResourcePath) return
        root.addProperty("accessWidener", awResourcePath)
        fabricModJson.writeText(PRETTY_GSON.toJson(root) + "\n")
    }

    /**
     * Appends [[accessTransformers]] entries to a processed neoforge.mods.toml if not already declared.
     */
    fun ensureNeoForgeAccessTransformers(neoforgeModsToml: File, atResourcePaths: List<String>) {
        if (!neoforgeModsToml.isFile || atResourcePaths.isEmpty()) return
        val existing = neoforgeModsToml.readText()
        val uncommented = stripTomlComments(existing)
        val missing = atResourcePaths.filter { path ->
            val escaped = Regex.escape(path)
            !Regex("""file\s*=\s*["']$escaped["']""").containsMatchIn(uncommented)
        }
        if (missing.isEmpty()) return
        val appended = buildString {
            append(existing.trimEnd())
            append("\n")
            for (path in missing) {
                append("\n[[accessTransformers]]\n")
                append("file = \"$path\"\n")
            }
        }
        neoforgeModsToml.writeText(appended)
    }

    /**
     * Appends missing Jar-in-Jar entries to fabric.mod.json's "jars" array without clobbering user entries.
     */
    fun ensureFabricJars(fabricModJson: File, jarPaths: List<String>) {
        if (!fabricModJson.isFile || jarPaths.isEmpty()) return
        val root = JsonParser.parseString(fabricModJson.readText()).asJsonObject
        val jars = root.getAsJsonArray("jars") ?: JsonArray().also { root.add("jars", it) }
        val existing = jars.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.get("file")?.asString }.toSet()
        var changed = false
        for (path in jarPaths) {
            if (path !in existing) {
                jars.add(JsonObject().apply { addProperty("file", path) })
                changed = true
            }
        }
        if (changed) {
            fabricModJson.writeText(PRETTY_GSON.toJson(root) + "\n")
        }
    }
}

internal object JarBytecodeTransformer {

    fun computeHash(version: String, files: List<File>, extraKeys: List<String> = emptyList()): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(version.toByteArray())
        md.update(0)
        extraKeys.sorted().forEach {
            md.update(it.toByteArray())
            md.update(0)
        }
        files.sortedBy { it.absolutePath }.forEach { f ->
            md.update(f.name.toByteArray())
            md.update(0)
            if (f.isFile) md.update(f.readBytes())
            md.update(0)
        }
        return HexFormat.of().formatHex(md.digest(), 0, 6)
    }

    fun applyClassTweaker(inputJar: File, outputJar: File, spec: ClassTweakerSpec) {
        if (spec.isEmpty) {
            outputJar.parentFile.mkdirs()
            Files.copy(inputJar.toPath(), outputJar.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return
        }
        val dirty = spec.dirtyClasses()
        transformJarClasses(inputJar, outputJar, dirty) { cw -> ClassTweakerVisitor(cw, spec) }
    }

    fun applyInterfaceInjection(inputJar: File, outputJar: File, injectedInterfaces: Map<String, List<String>>) {
        applyClassTweaker(inputJar, outputJar, ClassTweakerSpec(injectedInterfaces = injectedInterfaces))
    }

    fun applyAccessTransformer(inputJar: File, outputJar: File, spec: AccessTransformerSpec) {
        if (spec.isEmpty) {
            outputJar.parentFile.mkdirs()
            Files.copy(inputJar.toPath(), outputJar.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return
        }
        val dirty = spec.dirtyClasses()
        transformJarClasses(inputJar, outputJar, dirty) { cw -> AccessTransformerVisitor(cw, spec) }
    }

    /**
     * Publishes an AT-transformed Forge jar under a unique overlay version coordinate so Gradle's
     * global module cache never collides with the clean Layer-1 mavenizer artifact or other projects.
     */
    fun publishForgeOverlayRepo(
        baseRepoDir: File,
        baseVersion: String,
        overlayRepoDir: File,
        overlayVersion: String,
        atSpec: AccessTransformerSpec,
    ) {
        val baseDir = baseRepoDir.resolve("net/minecraftforge/forge/$baseVersion")
        val baseJar = baseDir.resolve("forge-$baseVersion.jar")
        val baseModule = baseDir.resolve("forge-$baseVersion.module")
        check(baseJar.isFile) { "Base mavenized Forge jar missing: ${baseJar.absolutePath}" }
        check(baseModule.isFile) { "Base mavenized Forge module metadata missing: ${baseModule.absolutePath}" }

        val targetDir = overlayRepoDir.resolve("net/minecraftforge/forge/$overlayVersion").apply { mkdirs() }
        val targetJar = targetDir.resolve("forge-$overlayVersion.jar")
        applyAccessTransformer(baseJar, targetJar, atSpec)

        val jarBytes = targetJar.readBytes()
        val size = jarBytes.size.toLong()
        val md5 = digestHex(jarBytes, "MD5")
        val sha1 = digestHex(jarBytes, "SHA-1")
        val sha256 = digestHex(jarBytes, "SHA-256")
        val sha512 = digestHex(jarBytes, "SHA-512")

        val moduleRoot = JsonParser.parseString(baseModule.readText()).asJsonObject
        moduleRoot.getAsJsonObject("component").addProperty("version", overlayVersion)
        val keptVariants = JsonArray()
        val baseJarName = "forge-$baseVersion.jar"
        val overlayJarName = "forge-$overlayVersion.jar"
        for (variantEl in moduleRoot.getAsJsonArray("variants")) {
            val variant = variantEl.asJsonObject
            val files = variant.getAsJsonArray("files") ?: continue
            val referencesBaseJar = files.any { it.asJsonObject.get("name")?.asString == baseJarName }
            if (!referencesBaseJar) continue
            for (fileEl in files) {
                val fObj = fileEl.asJsonObject
                if (fObj.get("name")?.asString == baseJarName) {
                    fObj.addProperty("name", overlayJarName)
                    fObj.addProperty("url", overlayJarName)
                    fObj.addProperty("size", size)
                    fObj.addProperty("md5", md5)
                    fObj.addProperty("sha1", sha1)
                    fObj.addProperty("sha256", sha256)
                    fObj.addProperty("sha512", sha512)
                }
            }
            keptVariants.add(variant)
        }
        moduleRoot.add("variants", keptVariants)

        targetDir.resolve("forge-$overlayVersion.module").writeText(PRETTY_GSON.toJson(moduleRoot) + "\n")

        val pomText = """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <!-- do_not_remove: published-with-gradle-metadata -->
              <modelVersion>4.0.0</modelVersion>
              <groupId>net.minecraftforge</groupId>
              <artifactId>forge</artifactId>
              <version>$overlayVersion</version>
            </project>
        """.trimIndent() + "\n"
        targetDir.resolve("forge-$overlayVersion.pom").writeText(pomText)
    }

    private fun digestHex(bytes: ByteArray, algorithm: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes))

    private fun transformJarClasses(
        inputJar: File,
        outputJar: File,
        dirtyClasses: Set<String>,
        visitorFactory: (ClassWriter) -> ClassVisitor,
    ) {
        atomicWrite(outputJar) { tmp ->
            ZipFile(inputJar).use { zf ->
                ZipOutputStream(tmp.outputStream().buffered()).use { zos ->
                    for (entry in zf.entries().asSequence()) {
                        if (entry.isDirectory || SideJarDiff.isSignatureFile(entry.name)) continue
                        val outEntry = ZipEntry(entry.name).apply { time = entry.time }
                        zos.putNextEntry(outEntry)
                        if (entry.name.endsWith(".class") && entry.name.removeSuffix(".class") in dirtyClasses) {
                            val bytes = zf.getInputStream(entry).readBytes()
                            val cr = ClassReader(bytes)
                            val cw = ClassWriter(0)
                            cr.accept(visitorFactory(cw), 0)
                            zos.write(cw.toByteArray())
                        } else {
                            zf.getInputStream(entry).use { it.transferTo(zos) }
                        }
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    private class ClassTweakerVisitor(
        cv: ClassVisitor,
        private val spec: ClassTweakerSpec,
    ) : ClassVisitor(Opcodes.ASM9, cv) {

        private var currentClass: String = ""
        private var isInterfaceClass: Boolean = false

        override fun visit(
            version: Int,
            access: Int,
            name: String,
            signature: String?,
            superName: String?,
            interfaces: Array<out String>?,
        ) {
            currentClass = name
            isInterfaceClass = (access and Opcodes.ACC_INTERFACE) != 0
            val newAccess = applyClassFlags(access, name)
            val injected = spec.injectedInterfaces[name].orEmpty()
            var newInterfaces = interfaces
            var newSignature = signature

            if (injected.isNotEmpty()) {
                val ifaceList = interfaces?.toMutableList() ?: mutableListOf()
                val addedRaw = mutableListOf<String>()
                for (entry in injected) {
                    val rawName = entry.substringBefore('<')
                    if (rawName !in ifaceList) {
                        ifaceList += rawName
                        addedRaw += entry
                    }
                }
                newInterfaces = ifaceList.toTypedArray()
                if (addedRaw.isNotEmpty() && (signature != null || addedRaw.any { '<' in it })) {
                    val baseSig = signature ?: buildDefaultClassSignature(superName, interfaces.orEmpty())
                    val extraSig = addedRaw.joinToString("") { "L$it;" }
                    newSignature = baseSig + extraSig
                }
            }

            super.visit(version, newAccess, name, newSignature, superName, newInterfaces)
        }

        override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
            super.visitInnerClass(name, outerName, innerName, applyClassFlags(access, name))
        }

        override fun visitField(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            value: Any?,
        ): FieldVisitor? {
            val flags = spec.fields[MemberKey(currentClass, name, descriptor)]
            var newAccess = access
            if (flags != null) {
                if (AwFieldFlag.ACCESSIBLE in flags) {
                    newAccess = makePublic(newAccess)
                }
                if (AwFieldFlag.MUTABLE in flags) {
                    newAccess = newAccess and Opcodes.ACC_FINAL.inv()
                }
            }
            return super.visitField(newAccess, name, descriptor, signature, value)
        }

        override fun visitMethod(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            exceptions: Array<out String>?,
        ): MethodVisitor? {
            val flags = spec.methods[MemberKey(currentClass, name, descriptor)]
            var newAccess = access
            if (flags != null) {
                val wasPrivate = (access and Opcodes.ACC_PRIVATE) != 0
                val isStatic = (access and Opcodes.ACC_STATIC) != 0
                val isInit = name == "<init>" || name == "<clinit>"
                val accessible = AwMethodFlag.ACCESSIBLE in flags
                val extendable = AwMethodFlag.EXTENDABLE in flags

                if (accessible && extendable) {
                    newAccess = makePublic(newAccess) and Opcodes.ACC_FINAL.inv()
                } else if (accessible) {
                    newAccess = makePublic(newAccess)
                    if (wasPrivate && !isStatic && !isInit && !isInterfaceClass) {
                        newAccess = newAccess or Opcodes.ACC_FINAL
                    }
                } else if (extendable) {
                    newAccess = newAccess and Opcodes.ACC_FINAL.inv()
                    if ((newAccess and Opcodes.ACC_PUBLIC) == 0) {
                        newAccess = if (isInterfaceClass) makePublic(newAccess) else makeProtected(newAccess)
                    }
                }
            }
            val mv = super.visitMethod(newAccess, name, descriptor, signature, exceptions) ?: return null
            return if (spec.methods.keys.any { it.owner == currentClass }) {
                InvokeSpecialFixer(mv, currentClass) { n, d ->
                    val f = spec.methods[MemberKey(currentClass, n, d)]
                    f != null && (AwMethodFlag.ACCESSIBLE in f || AwMethodFlag.EXTENDABLE in f)
                }
            } else mv
        }

        private fun applyClassFlags(access: Int, owner: String): Int {
            val flags = spec.classes[owner]
            val impliedExtendable = (access and Opcodes.ACC_INTERFACE) == 0 &&
                spec.methods.any { (k, v) -> k.owner == owner && AwMethodFlag.EXTENDABLE in v }
            if (flags == null && !impliedExtendable) return access
            var out = access
            if (impliedExtendable || (flags != null && (AwClassFlag.ACCESSIBLE in flags || AwClassFlag.EXTENDABLE in flags))) {
                out = makePublic(out)
            }
            if (impliedExtendable || (flags != null && AwClassFlag.EXTENDABLE in flags)) {
                out = out and Opcodes.ACC_FINAL.inv()
            }
            return out
        }

        private fun buildDefaultClassSignature(superName: String?, interfaces: Array<out String>): String = buildString {
            append('L').append(superName ?: "java/lang/Object").append(';')
            interfaces.forEach { append('L').append(it).append(';') }
        }
    }

    private class AccessTransformerVisitor(
        cv: ClassVisitor,
        private val spec: AccessTransformerSpec,
    ) : ClassVisitor(Opcodes.ASM9, cv) {

        private var currentClass: String = ""
        private var isInterfaceClass: Boolean = false

        override fun visit(
            version: Int,
            access: Int,
            name: String,
            signature: String?,
            superName: String?,
            interfaces: Array<out String>?,
        ) {
            currentClass = name
            isInterfaceClass = (access and Opcodes.ACC_INTERFACE) != 0
            val newAccess = spec.classes[name]?.applyTo(access) ?: access
            super.visit(version, newAccess, name, signature, superName, interfaces)
        }

        override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
            val newAccess = spec.classes[name]?.applyTo(access) ?: access
            super.visitInnerClass(name, outerName, innerName, newAccess)
        }

        override fun visitField(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            value: Any?,
        ): FieldVisitor? {
            val mod = combinedFieldMod(currentClass, name)
            val newAccess = mod?.applyTo(access) ?: access
            return super.visitField(newAccess, name, descriptor, signature, value)
        }

        override fun visitMethod(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            exceptions: Array<out String>?,
        ): MethodVisitor? {
            val mod = if (name == "<clinit>") null else combinedMethodMod(currentClass, name, descriptor)
            var newAccess = mod?.applyTo(access) ?: access
            if (isInterfaceClass || name == "<init>" || (newAccess and Opcodes.ACC_ABSTRACT) != 0) {
                newAccess = newAccess and Opcodes.ACC_FINAL.inv()
            }
            if (isInterfaceClass && (newAccess and Opcodes.ACC_PROTECTED) != 0) {
                newAccess = makePublic(newAccess)
            }
            val mv = super.visitMethod(newAccess, name, descriptor, signature, exceptions) ?: return null
            val hasMethodRules = currentClass in spec.wildcardMethods ||
                spec.methods.keys.any { it.owner == currentClass }
            return if (hasMethodRules) {
                InvokeSpecialFixer(mv, currentClass) { n, d ->
                    val m = combinedMethodMod(currentClass, n, d)
                    m != null && m.visibility != AtVisibility.PRIVATE
                }
            } else mv
        }

        private fun combinedFieldMod(owner: String, name: String): AtModifier? {
            val exact = spec.fields[MemberKey(owner, name)]
            val wild = spec.wildcardFields[owner]
            return when {
                exact != null && wild != null -> wild.mergeWith(exact)
                exact != null -> exact
                else -> wild
            }
        }

        private fun combinedMethodMod(owner: String, name: String, desc: String): AtModifier? {
            val exact = spec.methods[MemberKey(owner, name, desc)]
            val wild = spec.wildcardMethods[owner]
            return when {
                exact != null && wild != null -> wild.mergeWith(exact)
                exact != null -> exact
                else -> wild
            }
        }
    }

    private class InvokeSpecialFixer(
        mv: MethodVisitor,
        private val currentClass: String,
        private val isWidened: (String, String) -> Boolean,
    ) : MethodVisitor(Opcodes.ASM9, mv) {
        override fun visitMethodInsn(
            opcode: Int,
            owner: String,
            name: String,
            descriptor: String,
            isInterface: Boolean,
        ) {
            val fixedOpcode = if (
                opcode == Opcodes.INVOKESPECIAL &&
                owner == currentClass &&
                name != "<init>" &&
                isWidened(name, descriptor)
            ) {
                if (isInterface) Opcodes.INVOKEINTERFACE else Opcodes.INVOKEVIRTUAL
            } else {
                opcode
            }
            super.visitMethodInsn(fixedOpcode, owner, name, descriptor, isInterface)
        }
    }

    private fun makePublic(access: Int): Int =
        (access and (Opcodes.ACC_PRIVATE or Opcodes.ACC_PROTECTED).inv()) or Opcodes.ACC_PUBLIC

    private fun makeProtected(access: Int): Int =
        (access and (Opcodes.ACC_PRIVATE or Opcodes.ACC_PUBLIC).inv()) or Opcodes.ACC_PROTECTED
}

internal object UpstreamAccessScanner {

    private val TOML_AT_FILE_REGEX = Regex("""\[\[accessTransformers\]\]\s*(?:[^\[]*?)\bfile\s*=\s*["']([^"']+)["']""", RegexOption.DOT_MATCHES_ALL)

    /**
     * Scans upstream mod jars for Fabric transitive access wideners / class tweakers.
     */
    fun scanFabricTransitive(jars: Collection<File>): ClassTweakerSpec {
        var combined = ClassTweakerSpec.EMPTY
        for (jar in jars) {
            if (!jar.isFile || jar.extension != "jar") continue
            runCatching {
                ZipFile(jar).use { zf ->
                    val fmjEntry = zf.getEntry("fabric.mod.json") ?: return@use
                    val fmj = JsonParser.parseString(zf.getInputStream(fmjEntry).bufferedReader().readText()).asJsonObject
                    val awPath = fmj.get("accessWidener")?.takeIf { it.isJsonPrimitive }?.asString?.trimStart('/') ?: return@use
                    val awEntry = zf.getEntry(awPath) ?: return@use
                    val awText = zf.getInputStream(awEntry).bufferedReader().readText()
                    val parsed = AccessWidenerParser.parse(awText, "${jar.name}!$awPath").toTransitiveOnly()
                    if (!parsed.isEmpty) {
                        combined = combined.merge(parsed)
                    }
                }
            }
        }
        return combined
    }

    /**
     * Scans upstream mod jars for Forge / NeoForge access transformers (neoforge.mods.toml [[accessTransformers]]
     * or default META-INF/accesstransformer.cfg).
     */
    fun scanFmlAccessTransformers(jars: Collection<File>): AccessTransformerSpec {
        var combined = AccessTransformerSpec.EMPTY
        for (jar in jars) {
            if (!jar.isFile || jar.extension != "jar") continue
            runCatching {
                ZipFile(jar).use { zf ->
                    val paths = LinkedHashSet<String>()
                    val neoToml = zf.getEntry("META-INF/neoforge.mods.toml")
                    if (neoToml != null) {
                        val tomlText = stripTomlComments(zf.getInputStream(neoToml).bufferedReader().readText())
                        TOML_AT_FILE_REGEX.findAll(tomlText).forEach { m ->
                            paths += m.groupValues[1].trimStart('/')
                        }
                    }
                    if (zf.getEntry("META-INF/accesstransformer.cfg") != null) {
                        paths += "META-INF/accesstransformer.cfg"
                    }
                    for (path in paths) {
                        val entry = zf.getEntry(path) ?: continue
                        val text = zf.getInputStream(entry).bufferedReader().readText()
                        val parsed = AccessTransformerParser.parse(text, "${jar.name}!$path")
                        if (!parsed.isEmpty) {
                            combined = combined.merge(parsed)
                        }
                    }
                }
            }
        }
        return combined
    }
}
