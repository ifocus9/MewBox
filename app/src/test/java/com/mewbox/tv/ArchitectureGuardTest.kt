package com.mewbox.tv

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 架构分层与红线静态守卫单测，对应仓库根目录 AGENTS.md 第 4~6 节约束。
 */
class ArchitectureGuardTest {

    private data class LayerRule(
        val name: String,
        val pathMatcher: Regex,
        val forbiddenImport: Regex,
    )

    private val sourceRoot: File by lazy { resolveMainJavaRoot() }

    private val kotlinFiles: List<Pair<String, File>> by lazy {
        sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { file ->
                val rel = file.relativeTo(sourceRoot).invariantSeparatorsPath
                rel to file
            }
            .sortedBy { it.first }
            .toList()
    }

    @Test
    fun `architecture layer import boundaries are respected`() {
        val rules = listOf(
            LayerRule(
                name = "bean -> upper layers",
                pathMatcher = Regex("^com/mewbox/tv/bean/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.(db|catvod|engine|api|player|domain|di|ui)\.|com\.fongmi\.nodejs"""),
            ),
            LayerRule(
                name = "db -> ui/domain/player/engine",
                pathMatcher = Regex("^com/mewbox/tv/db/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.(ui|domain|player|engine)\.|com\.fongmi\.nodejs"""),
            ),
            LayerRule(
                name = "catvod -> engine/ui/db/player/domain",
                pathMatcher = Regex("^com/mewbox/tv/catvod/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.(engine|ui|db|player|domain)\.|com\.fongmi\.nodejs"""),
            ),
            LayerRule(
                name = "engine/nodejs -> ui/domain/player",
                pathMatcher = Regex("^(com/mewbox/tv/engine/|com/fongmi/nodejs/)"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.(ui|domain|player)\."""),
            ),
            LayerRule(
                name = "api -> ui/player",
                pathMatcher = Regex("^com/mewbox/tv/api/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.(ui|player)\."""),
            ),
            LayerRule(
                name = "player -> ui",
                pathMatcher = Regex("^com/mewbox/tv/player/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.ui\."""),
            ),
            LayerRule(
                name = "domain -> ui/compose/view",
                pathMatcher = Regex("^com/mewbox/tv/domain/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.ui\.|androidx\.compose\.|android\.view\."""),
            ),
            LayerRule(
                name = "di -> ui",
                pathMatcher = Regex("^com/mewbox/tv/di/"),
                forbiddenImport = Regex("""com\.mewbox\.tv\.ui\."""),
            ),
        )

        val violations = mutableListOf<String>()
        for ((relPath, file) in kotlinFiles) {
            val matchingRules = rules.filter { it.pathMatcher.containsMatchIn(relPath) }
            if (matchingRules.isEmpty()) continue
            file.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("import ")) return@forEachIndexed
                for (rule in matchingRules) {
                    if (rule.forbiddenImport.containsMatchIn(trimmed)) {
                        violations += "[${rule.name}] $relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        assertTrue(
            "发现违反分层边界的 import:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `no bare non-null assertions in main kotlin sources`() {
        val violations = scanNonCommentLines { relPath, lineNumber, codeLine ->
            if (codeLine.contains("!!")) "$relPath:$lineNumber: $codeLine" else null
        }
        assertTrue(
            "发现禁止的裸 !! 非空断言:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `no GlobalScope usage in main kotlin sources`() {
        val pattern = Regex("""\bGlobalScope\b""")
        val violations = scanNonCommentLines { relPath, lineNumber, codeLine ->
            if (pattern.containsMatchIn(codeLine)) "$relPath:$lineNumber: $codeLine" else null
        }
        assertTrue(
            "发现禁止的 GlobalScope 用法:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `mutable state and shared flows must be private`() {
        val declPattern = Regex("""\b(val|var)\b.*\bMutable(State|Shared)Flow\b""")
        val violations = mutableListOf<String>()
        for ((relPath, file) in kotlinFiles) {
            val lines = file.readLines()
            lines.forEachIndexed { idx, rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.startsWith("import ") || trimmed.startsWith("//") || trimmed.startsWith("*")) {
                    return@forEachIndexed
                }
                if (declPattern.containsMatchIn(trimmed) && !trimmed.contains("private ")) {
                    val prevLine = if (idx > 0) lines[idx - 1].trim() else ""
                    if (!prevLine.endsWith("private")) {
                        violations += "$relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }
        assertTrue(
            "发现未私有化的 MutableStateFlow / MutableSharedFlow:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun scanNonCommentLines(
        check: (relPath: String, lineNumber: Int, codeLine: String) -> String?,
    ): List<String> {
        val violations = mutableListOf<String>()
        for ((relPath, file) in kotlinFiles) {
            var inBlockComment = false
            file.readLines().forEachIndexed { idx, rawLine ->
                val line = stripComments(rawLine, inBlockComment)
                inBlockComment = line.second
                val code = line.first.trim()
                if (code.isNotEmpty()) {
                    check(relPath, idx + 1, code)?.let { violations += it }
                }
            }
        }
        return violations
    }

    private fun stripComments(line: String, startsInBlock: Boolean): Pair<String, Boolean> {
        val out = StringBuilder(line.length)
        var i = 0
        var inBlock = startsInBlock
        while (i < line.length) {
            if (inBlock) {
                val endIdx = line.indexOf("*/", i)
                if (endIdx < 0) return out.toString() to true
                inBlock = false
                i = endIdx + 2
            } else {
                val nextBlock = line.indexOf("/*", i)
                val nextLine = line.indexOf("//", i)
                when {
                    nextLine >= 0 && (nextBlock < 0 || nextLine < nextBlock) -> {
                        out.append(line, i, nextLine)
                        return out.toString() to false
                    }
                    nextBlock >= 0 -> {
                        out.append(line, i, nextBlock)
                        inBlock = true
                        i = nextBlock + 2
                    }
                    else -> {
                        out.append(line, i, line.length)
                        return out.toString() to false
                    }
                }
            }
        }
        return out.toString() to inBlock
    }

    private fun resolveMainJavaRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "app/src/main/java"),
            File(cwd, "src/main/java"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("无法定位 app/src/main/java，当前工作目录: ${cwd.absolutePath}")
    }
}
