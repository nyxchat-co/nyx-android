package com.nyx.nyxchat.architecture

/**
 * The Hilt graph of a set of Kotlin sources as text, for [PrePinInjectionGraphTest]: which types
 * building a type builds at once.
 *
 * Three kinds of binding are read, with comments blanked by [LayerSources.blankComments]:
 * - an `@Inject` constructor, primary or secondary (the seam pattern: an internal primary
 *   constructor for tests and a secondary `@Inject` one), whose parameters are its dependencies;
 * - a `@Binds` function, which binds its return type to its parameter;
 * - a `@Provides` function, which binds its return type to its parameters.
 *
 * A parameter of type `dagger.Lazy` or `javax.inject.Provider` is not built with its owner, so it
 * is no edge. Neither is a `Set` or `Map` (a multibinding, which no ratchet root needs). Qualifiers
 * are ignored: two bindings of one type with different qualifiers count as one, with the
 * dependencies of both, which can only report more than Dagger builds.
 *
 * What text cannot show stays out: a Lazy resolved in an `init` block, an entry point resolved by
 * hand inside a function, generated code. `KeyFreeProcessStartTest` covers the first at run time.
 */
internal class InjectionGraph private constructor(
    /** Each bound type, by qualified name, and the qualified names of the types it builds at once. */
    val bindings: Map<String, Set<String>>,
) {
    /** A dependency [InjectionGraph.pathTo] met with no binding and no [FRAMEWORK] provider. */
    class UnknownBindingException(message: String) : AssertionError(message)

    /**
     * The chain of eagerly built types from [root] to the first of [targets] it reaches, both ends
     * included, or null when it reaches none.
     *
     * @throws UnknownBindingException when a type on the way has no binding, so the walk fails closed
     */
    fun pathTo(root: String, targets: Set<String>): List<String>? {
        val parent = mutableMapOf<String, String?>(root to null)
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            if (type in targets) return generateSequence(type) { parent[it] }.toList().reversed()
            val dependencies = bindings[type]
            if (dependencies == null) {
                if (type in FRAMEWORK) continue
                val path = generateSequence(type) { parent[it] }.toList().reversed().joinToString(" -> ")
                throw UnknownBindingException("no binding for $type, reached by $path")
            }
            for (dependency in dependencies) {
                if (dependency !in parent) {
                    parent[dependency] = type
                    queue.addLast(dependency)
                }
            }
        }
        return null
    }

    companion object {
        /** Types Hilt provides itself: the application context, the Application, a ViewModel's saved state and an activity's retained lifecycle. */
        val FRAMEWORK = setOf("android.content.Context", "android.app.Application", "androidx.lifecycle.SavedStateHandle", "dagger.hilt.android.ActivityRetainedLifecycle")

        private val CUT = setOf("dagger.Lazy", "javax.inject.Provider")
        private val COLLECTIONS = setOf("Set", "Map", "List", "kotlin.collections.Set", "kotlin.collections.Map", "kotlin.collections.List")

        private val PACKAGE = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
        private val IMPORT = Regex("""^\s*import\s+([\w.]+)(?:\s+as\s+(\w+))?""", RegexOption.MULTILINE)
        private val TYPE_DECLARATION = Regex("""\b(?:class|interface|object)\s+(\w+)""")
        private val CLASS_DECLARATION = Regex("""\bclass\s+(\w+)""")
        private val PRIMARY_INJECT = Regex("""\bclass\s+(\w+)(?:\s*<[^>]*>)?\s*(?:@[\w.]+(?:\([^)]*\))?\s*)*@Inject\s+(?:(?:internal|private|protected|public)\s+)?constructor\s*\(""")
        private val ANY_INJECT_CONSTRUCTOR = Regex("""@Inject\s+(?:(?:internal|private|protected|public)\s+)?constructor\s*\(""")
        private val MODULE_FUNCTION = Regex("""@(Binds|Provides)\b""")
        private val FUNCTION = Regex("""\bfun\s+\w+\s*\(""")
        private val ANNOTATION = Regex("""@[\w.]+(?::[\w.]+)?(?:\([^)]*\))?""")
        private val INJECT_FIELD = Regex("""@Inject\s+(?:lateinit\s+)?var\s+\w+\s*:\s*([^\n=]+)""")
        private val ENTRY_POINT = Regex("""@EntryPoint\b[^{]*?\binterface\s+\w+""")
        private val ENTRY_POINT_ACCESSOR = Regex("""\bfun\s+\w+\s*\(\s*\)\s*:\s*([\w.<>?, ]+)""")

        /** Parses [sources], keyed by path, into one graph. */
        fun of(sources: Map<String, String>): InjectionGraph {
            val files = sources.mapValues { (_, text) -> ParsedFile.of(LayerSources.blankComments(text)) }
            val declared = files.values.flatMap { file -> file.declaredTypes.map { "${file.packageName}.$it" } }.toSet()
            val bindings = mutableMapOf<String, MutableSet<String>>()
            for ((path, file) in files) {
                fun bind(type: String?, dependencies: List<String>) {
                    if (type == null) return
                    bindings.getOrPut(type) { mutableSetOf() } += dependencies
                }
                for (injection in file.injectConstructors) {
                    bind("${file.packageName}.${injection.owner}", injection.parameters.mapNotNull { file.dependency(it, declared, path) })
                }
                for (function in file.moduleFunctions) {
                    if (function.intoCollection) continue
                    bind(file.resolve(function.returnType, declared), function.parameters.mapNotNull { file.dependency(it, declared, path) })
                }
            }
            return InjectionGraph(bindings)
        }

        /**
         * The types built when [source] is created: its `@Inject` fields, with a `dagger.Lazy` or a
         * `Provider` taken for the type it hands out, since the owner resolves it right away.
         */
        fun injectedFields(source: String, allSources: Map<String, String>): List<String> {
            val file = ParsedFile.of(LayerSources.blankComments(source))
            val declared = declaredTypes(allSources)
            return INJECT_FIELD.findAll(file.text).map { file.resolveUnwrapped(it.groupValues[1], declared) }.toList()
        }

        /** The types the `@EntryPoint` interfaces in [allSources] hand out. */
        fun entryPointTypes(allSources: Map<String, String>): List<String> {
            val declared = declaredTypes(allSources)
            return allSources.values.flatMap { source ->
                val file = ParsedFile.of(LayerSources.blankComments(source))
                ENTRY_POINT.findAll(file.text).flatMap { match ->
                    val open = file.text.indexOf('{', match.range.last)
                    val body = file.text.substring(open, closingBrace(file.text, open))
                    ENTRY_POINT_ACCESSOR.findAll(body).map { file.resolveUnwrapped(it.groupValues[1], declared) }
                }.toList()
            }
        }

        private fun declaredTypes(allSources: Map<String, String>): Set<String> = allSources.values.flatMap { source ->
            val file = ParsedFile.of(LayerSources.blankComments(source))
            file.declaredTypes.map { "${file.packageName}.$it" }
        }.toSet()

        /** The index of the quote that closes the string or char literal opened at [open]; braces inside it are not code. */
        private fun literalEnd(text: String, open: Int): Int {
            val quote = text[open]
            if (text.startsWith("\"\"\"", open)) {
                val end = text.indexOf("\"\"\"", open + 3)
                return if (end < 0) text.length - 1 else end + 2
            }
            var i = open + 1
            while (i < text.length && text[i] != quote) {
                if (text[i] == '\\') i++
                if (text[i] == '\n') return open
                i++
            }
            return minOf(i, text.length - 1)
        }

        /** The index of the parenthesis that closes the one at [open]. */
        private fun closingParen(text: String, open: Int): Int {
            var depth = 0
            var i = open
            while (i < text.length) {
                when (text[i]) {
                    '"', '\'' -> i = literalEnd(text, i)
                    '(' -> depth++
                    ')' -> if (--depth == 0) return i
                }
                i++
            }
            error("unbalanced parenthesis at $open")
        }

        /** The index of the brace that closes the one at [open]. */
        private fun closingBrace(text: String, open: Int): Int {
            var depth = 0
            var i = open
            while (i < text.length) {
                when (text[i]) {
                    '"', '\'' -> i = literalEnd(text, i)
                    '{' -> depth++
                    '}' -> if (--depth == 0) return i
                }
                i++
            }
            error("unbalanced brace at $open")
        }

        /** [text] split at the commas outside brackets, with function arrows kept whole. */
        private fun splitTopLevel(text: String): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            var start = 0
            val flat = text.replace("->", "~~")
            for (i in flat.indices) {
                when (flat[i]) {
                    '(', '<', '[', '{' -> depth++
                    ')', '>', ']', '}' -> depth--
                    ',' -> if (depth == 0) {
                        parts += text.substring(start, i)
                        start = i + 1
                    }
                }
            }
            parts += text.substring(start)
            return parts.map { it.trim() }.filter { it.isNotEmpty() }
        }

        /** The declared type of one parameter, `name: Type = default`, with its annotations. */
        private fun parameterType(parameter: String): String {
            val withoutAnnotations = ANNOTATION.replace(parameter, " ")
            val colon = withoutAnnotations.indexOf(':')
            require(colon >= 0) { "no type in parameter '$parameter'" }
            val afterColon = withoutAnnotations.substring(colon + 1)
            var depth = 0
            for (i in afterColon.indices) {
                when (afterColon[i]) {
                    '(', '<', '[' -> depth++
                    ')', '>', ']' -> depth--
                    '=' -> if (depth == 0 && afterColon.getOrNull(i + 1) != '>') return afterColon.substring(0, i).trim()
                }
            }
            return afterColon.trim()
        }
    }

    private class InjectConstructor(val owner: String, val parameters: List<String>)

    private class ModuleFunction(val returnType: String, val parameters: List<String>, val intoCollection: Boolean)

    private class ParsedFile(
        val text: String,
        val packageName: String,
        val imports: Map<String, String>,
        val declaredTypes: List<String>,
        val injectConstructors: List<InjectConstructor>,
        val moduleFunctions: List<ModuleFunction>,
    ) {
        /** The qualified name of the type of [parameter], or null when building the owner does not build it. */
        fun dependency(parameter: String, declared: Set<String>, path: String): String? {
            val type = ANNOTATION.replace(parameterType(parameter), " ").trim().removeSuffix("?").trim()
            val base = type.substringBefore('<').trim()
            val qualifiedBase = qualify(base, declared)
            if (qualifiedBase in CUT) return null
            if (base in COLLECTIONS || qualifiedBase in COLLECTIONS) return null
            require('<' !in type) { "$path: generic dependency '$type' is not modelled" }
            return qualifiedBase
        }

        /** The qualified name of [typeText], with a `dagger.Lazy` or `Provider` unwrapped. */
        fun resolveUnwrapped(typeText: String, declared: Set<String>): String {
            val type = ANNOTATION.replace(typeText, " ").trim().removeSuffix("?").trim()
            val base = type.substringBefore('<').trim()
            if (qualify(base, declared) in CUT) {
                return resolveUnwrapped(type.substringAfter('<').substringBeforeLast('>'), declared)
            }
            return qualify(base, declared)
        }

        fun resolve(typeText: String, declared: Set<String>): String? {
            val type = ANNOTATION.replace(typeText, " ").trim().removeSuffix("?").trim()
            if (type.isEmpty()) return null
            return qualify(type.substringBefore('<').trim(), declared)
        }

        private fun qualify(name: String, declared: Set<String>): String {
            require(name.isNotEmpty()) { "empty type name in $packageName" }
            val first = name.substringBefore('.')
            if ('.' in name && first.first().isLowerCase()) return name
            val rest = name.removePrefix(first)
            imports[first]?.let { return it + rest }
            val local = "$packageName.$first"
            if (local in declared) return local + rest
            return name
        }

        companion object {
            fun of(text: String): ParsedFile {
                val packageName = PACKAGE.find(text)?.groupValues?.get(1).orEmpty()
                val imports = IMPORT.findAll(text).associate { match ->
                    val qualified = match.groupValues[1]
                    (match.groupValues[2].ifEmpty { qualified.substringAfterLast('.') }) to qualified
                }
                val declaredTypes = TYPE_DECLARATION.findAll(text).map { it.groupValues[1] }.toList()
                return ParsedFile(text, packageName, imports, declaredTypes, injectConstructors(text), moduleFunctions(text))
            }

            private fun injectConstructors(text: String): List<InjectConstructor> {
                val primary = PRIMARY_INJECT.findAll(text).associate { match -> (match.range.last) to match.groupValues[1] }
                val bodies = classBodies(text)
                return ANY_INJECT_CONSTRUCTOR.findAll(text).map { match ->
                    val open = match.range.last
                    val owner = primary[open]
                        ?: bodies.filter { (_, body) -> open in body }.minByOrNull { (_, body) -> body.last - body.first }?.first
                        ?: error("no class owns the @Inject constructor at offset $open")
                    InjectConstructor(owner, splitTopLevel(text.substring(open + 1, closingParen(text, open))))
                }.toList()
            }

            /**
             * Each class and the range of its body, for a secondary constructor inside it. A class
             * with no body of its own would take the next class's; the class declared closest
             * before a body owns it.
             */
            private fun classBodies(text: String): List<Pair<String, IntRange>> = CLASS_DECLARATION.findAll(text).mapNotNull { match ->
                var i = match.range.last + 1
                var parens = 0
                while (i < text.length && !(text[i] == '{' && parens == 0)) {
                    when (text[i]) {
                        '(' -> parens++
                        ')' -> parens--
                    }
                    i++
                }
                if (i >= text.length) return@mapNotNull null
                Triple(match.groupValues[1], match.range.first, i..closingBrace(text, i))
            }.toList()
                .groupBy { (_, _, body) -> body }
                .map { (body, owners) -> owners.maxBy { (_, declaredAt, _) -> declaredAt }.first to body }

            private fun moduleFunctions(text: String): List<ModuleFunction> = MODULE_FUNCTION.findAll(text).map { match ->
                val function = FUNCTION.find(text, match.range.last) ?: error("no function after @${match.groupValues[1]}")
                val annotations = text.substring(match.range.first, function.range.first)
                val open = function.range.last
                val close = closingParen(text, open)
                val afterParameters = text.substring(close + 1).trimStart()
                require(afterParameters.startsWith(":")) { "@${match.groupValues[1]} ${function.value} declares no return type" }
                val returnType = afterParameters.substring(1).takeWhile { it != '=' && it != '{' && it != '\n' }.trim()
                ModuleFunction(
                    returnType = returnType,
                    parameters = splitTopLevel(text.substring(open + 1, close)),
                    intoCollection = "@IntoSet" in annotations || "@IntoMap" in annotations || "@ElementsIntoSet" in annotations,
                )
            }.toList()
        }
    }
}
