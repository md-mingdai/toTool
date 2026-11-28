package com.mingdai.toTool.markdown

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Built-in Markdown rendering presets.
 *
 * The CSS lives in `assets/markdown/markdown.css`; changing [id] changes the
 * body class (`theme-github`, `theme-vitepress`, `theme-blog`). The background
 * colors are also used before the WebView paints its first frame and when
 * filling the export bitmap.
 */
enum class MarkdownStyle(
    val id: String,
    val label: String,
    val lightBackground: Int,
    val darkBackground: Int,
) {
    GITHUB(
        id = "github",
        label = "GitHub",
        lightBackground = 0xFFFFFFFF.toInt(),
        darkBackground = 0xFF0D1117.toInt(),
    ),
    VITEPRESS(
        id = "vitepress",
        label = "VitePress",
        lightBackground = 0xFFFFFFFF.toInt(),
        darkBackground = 0xFF1B1B1F.toInt(),
    ),
    BLOG(
        id = "blog",
        label = "Sky",
        lightBackground = 0xFFEDEDED.toInt(),
        darkBackground = 0xFF19191D.toInt(),
    );

    fun background(dark: Boolean): Int = if (dark) darkBackground else lightBackground
}

/**
 * Converts Markdown to a self-contained HTML page.
 *
 * Raw HTML in the source is escaped (rather than passed through), and links are
 * sanitized by commonmark-java. That keeps a pasted document from injecting a
 * script into the preview WebView. Code highlighting and task-list classes are
 * added by scripts embedded in this page; highlight.js itself is bundled under
 * `assets/markdown/` and does not touch the network.
 */
object MarkdownRenderer {
    private val assetCache = HashMap<String, String>()
    private var inlineKatexCssCache: String? = null
    private var highlightBase64Cache: String? = null

    fun render(
        context: Context,
        markdown: String,
        style: MarkdownStyle,
        dark: Boolean,
        viewportWidthCss: Int? = null,
    ): String {
        val body = renderBody(context, markdown)
        val css = asset(context, "markdown/markdown.css")
        val highlight = asset(context, "markdown/highlight.min.js")
            .replace("</script", "<\\/script")
        val bodyClass = "theme-${style.id}" + if (dark) " dark" else ""
        val colorScheme = if (dark) "dark" else "light"
        val viewport = if (viewportWidthCss != null && viewportWidthCss > 0) {
            "width=$viewportWidthCss, initial-scale=1.0"
        } else {
            "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no"
        }

        return """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <base href="${MarkdownAssetServer.BASE_URL}">
            <meta name="viewport" content="$viewport">
            <meta name="color-scheme" content="$colorScheme">
            <link rel="stylesheet" href="markdown/katex/katex.min.css">
            <style>$css</style>
            </head>
            <body class="$bodyClass">
            <article class="markdown-body">$body</article>
            <script src="markdown/katex/katex.min.js"></script>
            <script>$highlight</script>
            <script>
            (function () {
                function decorate() {
                    try {
                        document.querySelectorAll('[data-tex]').forEach(function (node) {
                            var tex = node.getAttribute('data-tex') || '';
                            try {
                                if (window.katex) {
                                    katex.render(tex, node, {
                                        displayMode: node.classList.contains('math-display'),
                                        throwOnError: false,
                                        strict: false
                                    });
                                } else {
                                    node.textContent = tex;
                                }
                            } catch (e) {
                                node.textContent = tex;
                            }
                        });
                    } catch (e) {}
                    try {
                        if (window.hljs) hljs.highlightAll();
                    } catch (e) {}
                    try {
                        document.querySelectorAll('li > input[type="checkbox"]').forEach(function (box) {
                            if (box.parentElement) {
                                box.parentElement.classList.add('task-list-item');
                                if (box.parentElement.parentElement) {
                                    box.parentElement.parentElement.classList.add('task-list');
                                }
                            }
                        });
                    } catch (e) {}
                }
                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', decorate);
                } else {
                    decorate();
                }
            })();
            </script>
            </body>
            </html>
        """.trimIndent().trimStart()
    }


private data class MathSnippet(val tex: String, val display: Boolean)

private data class MathProtection(
    val text: String,
    val snippets: List<MathSnippet>,
    val literals: List<String>,
)

private const val MATH_TOKEN_PREFIX = "@@TTMATH"
private val TableDividerCell = Regex(""":?-{3,}:?""")
private val RawTableTokenRegex = Regex("(?s)<p>\\s*@@TTTABLE(\\d+)@@\\s*</p>|@@TTTABLE(\\d+)@@")
private const val ALLOWED_TABLE_TAGS = "table|thead|tbody|tfoot|tr|th|td|caption|br|strong|em|b|i|code"
private val RawTableScriptRegex = Regex("(?is)<script\\b.*?</script>")
private val RawTableStyleRegex = Regex("(?is)<style\\b.*?</style>")
private val RawTableCommentRegex = Regex("(?s)<!--.*?-->")
private val RawTableAllowedTagRegex = Regex("(?i)<(/?)\\s*($ALLOWED_TABLE_TAGS)\\b[^>]*>")
private val RawTableUnknownTagRegex = Regex("(?is)<(?!/?(?:$ALLOWED_TABLE_TAGS)\\b)[^>]*>")

/**
 * CommonMark 会把数学公式里的 `_`、`*` 当成强调语法，所以先把公式替换成占位符，
 * 渲染完成后再换回 KaTeX 的 data-tex 节点。扫描时跳过围栏代码和行内代码。
 */
private fun protectMath(markdown: String): MathProtection {
    val snippets = mutableListOf<MathSnippet>()
    val literals = mutableListOf<String>()
    val out = StringBuilder(markdown.length)
    var i = 0
    var inFence = false
    var fenceMarker = ""
    var missingDisplayCloser = false
    var missingParenCloser = false
    var missingBracketCloser = false
    val failedTickLengths = HashSet<Int>()
    while (i < markdown.length) {
        if (i == 0 || markdown[i - 1] == '\n') {
            val lineEnd = markdown.indexOf('\n', i).let { if (it < 0) markdown.length else it }
            val line = markdown.substring(i, lineEnd)
            val trimmed = line.trimStart()
            val marker = when {
                trimmed.startsWith("```") -> "```"
                trimmed.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (inFence) {
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                if (marker == fenceMarker) inFence = false
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
            if (marker != null) {
                inFence = true
                fenceMarker = marker
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
        }
        val ch = markdown[i]
        if (ch == '`') {
            var runEnd = i
            while (runEnd < markdown.length && markdown[runEnd] == '`') runEnd++
            val tickLength = runEnd - i
            if (tickLength in failedTickLengths) {
                out.append(markdown, i, runEnd)
                i = runEnd
                continue
            }
            val close = findClosingBacktickRun(markdown, runEnd, tickLength)
            if (close >= 0) {
                out.append(markdown, i, close)
                i = close
            } else {
                failedTickLengths += tickLength
                out.append(markdown, i, runEnd)
                i = runEnd
            }
            continue
        }
        if (ch == '\\' && i + 1 < markdown.length) {
            val next = markdown[i + 1]
            if (next == '(' || next == '[') {
                val missing = if (next == '(') missingParenCloser else missingBracketCloser
                if (!missing) {
                    val closeToken = if (next == '(') "\\)" else "\\]"
                    val end = findUnescaped(markdown, closeToken, i + 2)
                    if (end > i + 2) {
                        snippets += MathSnippet(markdown.substring(i + 2, end), next == '[')
                        out.append(MATH_TOKEN_PREFIX).append(snippets.lastIndex).append("@@")
                        i = end + 2
                        continue
                    }
                    if (next == '(') missingParenCloser = true else missingBracketCloser = true
                }
            }
            out.append(ch).append(next)
            i += 2
            continue
        }
        if (ch == '$' && i + 1 < markdown.length) {
            if (markdown[i + 1] == '$') {
                if (!missingDisplayCloser) {
                    val end = findUnescaped(markdown, "$$", i + 2)
                    if (end > i + 2) {
                        val tex = markdown.substring(i + 2, end)
                        if (looksLikeMath(tex)) {
                            snippets += MathSnippet(tex, true)
                            out.append(MATH_TOKEN_PREFIX).append(snippets.lastIndex).append("@@")
                            i = end + 2
                            continue
                        }
                        literals += markdown.substring(i, end + 2)
                        out.append("@@TTLIT").append(literals.lastIndex).append("@@")
                        i = end + 2
                        continue
                    }
                    missingDisplayCloser = true
                }
                out.append("$$")
                i += 2
                continue
            }
            val end = findInlineDollar(markdown, i + 1)
            if (end > i + 1) {
                val tex = markdown.substring(i + 1, end)
                if (looksLikeMath(tex)) {
                    snippets += MathSnippet(tex, false)
                    out.append(MATH_TOKEN_PREFIX).append(snippets.lastIndex).append("@@")
                    i = end + 1
                    continue
                }
                literals += markdown.substring(i, end + 1)
                out.append("@@TTLIT").append(literals.lastIndex).append("@@")
                i = end + 1
                continue
            }
        }
        out.append(ch)
        i++
    }
    return MathProtection(out.toString(), snippets, literals)
}


private fun protectRawTables(markdown: String): Pair<String, List<String>> {
    val tables = mutableListOf<String>()
    val out = StringBuilder(markdown.length)
    var i = 0
    var inFence = false
    var fenceMarker = ""
    val failedTickLengths = HashSet<Int>()
    var missingTableCloser = false
    while (i < markdown.length) {
        if (i == 0 || markdown[i - 1] == '\n') {
            val lineEnd = markdown.indexOf('\n', i).let { if (it < 0) markdown.length else it }
            val line = markdown.substring(i, lineEnd)
            val trimmed = line.trimStart()
            val marker = when {
                trimmed.startsWith("```") -> "```"
                trimmed.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (inFence) {
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                if (marker == fenceMarker) inFence = false
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
            if (marker != null) {
                inFence = true
                fenceMarker = marker
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
        }
        if (markdown[i] == '`') {
            var runEnd = i
            while (runEnd < markdown.length && markdown[runEnd] == '`') runEnd++
            val tickLength = runEnd - i
            if (tickLength in failedTickLengths) {
                out.append(markdown, i, runEnd)
                i = runEnd
                continue
            }
            val close = findClosingBacktickRun(markdown, runEnd, tickLength)
            if (close >= 0) {
                out.append(markdown, i, close)
                i = close
            } else {
                failedTickLengths += tickLength
                out.append(markdown, i, runEnd)
                i = runEnd
            }
            continue
        }
        val open = markdown.regionMatches(i, "<table", 0, 6, ignoreCase = true)
        val boundary = i + 6 >= markdown.length || markdown[i + 6].isWhitespace() || markdown[i + 6] == '>'
        if (open && boundary && !missingTableCloser) {
            val end = markdown.indexOf("</table>", i, ignoreCase = true)
            if (end >= 0) {
                val raw = markdown.substring(i, end + 8)
                tables += sanitizeRawTable(raw)
                out.append("@@TTTABLE").append(tables.lastIndex).append("@@")
                i = end + 8
                continue
            }
            missingTableCloser = true
        }
        out.append(markdown[i])
        i++
    }
    return out.toString() to tables
}

/** 保护反斜杠转义，避免 `\\**粗体\\**` 这类写法被 CommonMark 拆成强调。 */
private fun protectEscapes(markdown: String): Pair<String, List<Char>> {
    val escapes = mutableListOf<Char>()
    val out = StringBuilder(markdown.length)
    var i = 0
    var inFence = false
    var fenceMarker = ""
    val failedTickLengths = HashSet<Int>()
    while (i < markdown.length) {
        if (i == 0 || markdown[i - 1] == '\n') {
            val lineEnd = markdown.indexOf('\n', i).let { if (it < 0) markdown.length else it }
            val line = markdown.substring(i, lineEnd)
            val trimmed = line.trimStart()
            val marker = when {
                trimmed.startsWith("```") -> "```"
                trimmed.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (inFence) {
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                if (marker == fenceMarker) inFence = false
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
            if (marker != null) {
                inFence = true
                fenceMarker = marker
                out.append(line)
                if (lineEnd < markdown.length) out.append('\n')
                i = if (lineEnd < markdown.length) lineEnd + 1 else markdown.length
                continue
            }
        }
        val ch = markdown[i]
        if (ch == '`') {
            var runEnd = i
            while (runEnd < markdown.length && markdown[runEnd] == '`') runEnd++
            val tickLength = runEnd - i
            if (tickLength in failedTickLengths) {
                out.append(markdown, i, runEnd)
                i = runEnd
                continue
            }
            val close = findClosingBacktickRun(markdown, runEnd, tickLength)
            if (close >= 0) {
                out.append(markdown, i, close)
                i = close
            } else {
                failedTickLengths += tickLength
                out.append(markdown, i, runEnd)
                i = runEnd
            }
            continue
        }
        if (ch == '\\' && i + 1 < markdown.length && isEscapablePunctuation(markdown[i + 1])) {
            val escaped = markdown[i + 1]
            // `\\**粗体\\**` 里反斜杠只转义第一个星号，第二个星号仍会开启强调；
            // 对 * / _ / ~ 这类格式字符的连续串一并按字面处理。反斜杠本身不能这样
            // 扩展，否则 `\\` 会从“一个反斜杠”变成两个。
            val protectRun = escaped == '*' || escaped == '_' || escaped == '~'
            var cursor = i + 1
            if (protectRun) {
                while (cursor < markdown.length && markdown[cursor] == escaped) {
                    escapes += escaped
                    out.append("@@TTESC").append(escapes.lastIndex).append("@@")
                    cursor++
                }
            } else {
                escapes += escaped
                out.append("@@TTESC").append(escapes.lastIndex).append("@@")
                cursor = i + 2
            }
            i = cursor
            continue
        }
        out.append(ch)
        i++
    }
    return out.toString() to escapes
}

private fun isEscapablePunctuation(ch: Char): Boolean =
    ch in "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

private fun restoreEscapes(html: String, escapes: List<Char>): String {
    if (escapes.isEmpty()) return html
    return Regex("@@TTESC(\\d+)@@").replace(html) { match ->
        val index = match.groupValues[1].toIntOrNull()
        val ch = index?.let(escapes::getOrNull)
        if (ch == null) match.value else escapeHtmlChar(ch)
    }
}

private fun restoreLiterals(html: String, literals: List<String>): String {
    if (literals.isEmpty()) return html
    return Regex("@@TTLIT(\\d+)@@").replace(html) { match ->
        val index = match.groupValues[1].toIntOrNull()
        val value = index?.let(literals::getOrNull)
        if (value == null) match.value else escapeHtmlText(value)
    }
}

private fun escapeHtmlText(value: String): String = buildString(value.length + 8) {
    value.forEach { ch ->
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '\n' -> append("<br>\n")
            else -> append(ch)
        }
    }
}

private fun escapeHtmlChar(ch: Char): String = when (ch) {
    '&' -> "&amp;"
    '<' -> "&lt;"
    '>' -> "&gt;"
    '"' -> "&quot;"
    else -> ch.toString()
}

/** 只保留表格相关标签并去掉所有属性，避免把原始 HTML 直接注入 WebView。 */
private fun sanitizeRawTable(raw: String): String {
    var value = raw
        .replace(RawTableScriptRegex, "")
        .replace(RawTableStyleRegex, "")
        .replace(RawTableCommentRegex, "")
    value = RawTableAllowedTagRegex.replace(value) { match ->
        "<${match.groupValues[1]}${match.groupValues[2].lowercase()}>"
    }
    value = RawTableUnknownTagRegex.replace(value, "")
    return value
}

/** CommonMark 代码段必须由相同长度的反引号串闭合；不能把更长串的一部分当闭合。 */
/**
 * 避免把 `$$不是链接$$`、`$https://...$` 这样的普通美元文本当成公式。
 * 真正的公式通常含反斜杠、上下标、等号或括号等结构。
 */
private fun looksLikeMath(tex: String): Boolean {
    if (tex.isBlank()) return false
    if (tex.length == 1 && tex[0].isLetter()) return true
    return tex.any { it == '\\' || it in "^_{}=+-*<>|&()[]" }
}

private fun findClosingBacktickRun(text: String, start: Int, runLength: Int): Int {
    var index = start
    while (index < text.length) {
        if (text[index] == '\n' &&
            index + 1 < text.length &&
            text[index + 1] == '\n'
        ) {
            // 不把跨空行的反引号当成代码段，避免一个未闭合的 ` 吞掉后面的整篇内容。
            return -1
        }
        if (text[index] != '`') {
            index++
            continue
        }
        val runStart = index
        while (index < text.length && text[index] == '`') index++
        if (index - runStart == runLength) return index
    }
    return -1
}

private fun findUnescaped(text: String, token: String, start: Int): Int {
    var index = text.indexOf(token, start)
    while (index >= 0) {
        var backslashes = 0
        var cursor = index - 1
        while (cursor >= start && text[cursor] == '\\') {
            backslashes++
            cursor--
        }
        if (backslashes % 2 == 0) return index
        index = text.indexOf(token, index + 1)
    }
    return -1
}

private fun findInlineDollar(text: String, start: Int): Int {
    var index = start
    while (index < text.length) {
        val ch = text[index]
        if (ch == '\n') return -1
        if (ch == '$' && (index == start || text[index - 1] != '\\')) return index
        index++
    }
    return -1
}

private fun restoreMath(html: String, snippets: List<MathSnippet>): String {
    if (snippets.isEmpty()) return html
    return Regex("@@TTMATH(\\d+)@@").replace(html) { match ->
        val index = match.groupValues[1].toIntOrNull()
        val snippet = index?.let(snippets::getOrNull)
        if (snippet == null) {
            match.value
        } else {
            val css = if (snippet.display) "math-display" else "math-inline"
            "<span class=\"$css\" data-tex=\"${escapeAttribute(snippet.tex)}\"></span>"
        }
    }
}

private fun escapeAttribute(value: String): String = buildString(value.length + 16) {
    value.forEach { ch ->
        when (ch) {
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '\n' -> append("&#10;")
            '\r' -> append("&#13;")
            else -> append(ch)
        }
    }
}

/** GFM 表格要求前面有空行；用户直接接在段落后面时补一个空行。 */
private fun normalizeTables(markdown: String): String {
    if ('|' !in markdown) return markdown
    val lines = markdown.split('\n')
    if (lines.size < 3) return markdown
    val out = mutableListOf<String>()
    var inFence = false
    for (line in lines) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) inFence = !inFence
        if (!inFence && out.size >= 2 && isTableDivider(line) &&
            isTableRow(out.last()) && out[out.size - 1].contains('|') &&
            out[out.size - 2].isNotBlank() && !isTableRow(out[out.size - 2])
        ) {
            val header = out.removeAt(out.lastIndex)
            out.add("")
            out.add(header)
        }
        out.add(line)
    }
    return out.joinToString("\n")
}

private const val BareImageUrlPattern =
    """https?://\S+?\.(?:png|jpe?g|gif|webp|svg|bmp|avif|ico)(?:[?#]\S*)?"""
private val BareImageLine = Regex("""^($BareImageUrlPattern)$""", RegexOption.IGNORE_CASE)
private val BareImageTitleLine =
    Regex("""^($BareImageUrlPattern)\s+"([^"]*)"$""", RegexOption.IGNORE_CASE)
private val BareLinkedImageLine =
    Regex("""^($BareImageUrlPattern)\]\((\S+)\)$""", RegexOption.IGNORE_CASE)

/**
 * 很多文档直接粘贴图片地址；CommonMark 只会把它变成链接。这里把独占一段的
 * 图片地址当作图片渲染，并兼容 URL 后跟标题以及被误删了开头的链接式图片。
 */
private fun normalizeBareImageUrls(markdown: String): String {
    if (!markdown.contains("://")) return markdown
    val lines = markdown.split('\n')
    var inFence = false
    var fenceMarker = ""
    val out = StringBuilder(markdown.length)
    for (index in lines.indices) {
        val line = lines[index]
        val trimmed = line.trim()
        val marker = when {
            trimmed.startsWith("```") -> "```"
            trimmed.startsWith("~~~") -> "~~~"
            else -> null
        }
        var converted = line
        if (inFence) {
            if (marker == fenceMarker) inFence = false
        } else if (marker != null) {
            inFence = true
            fenceMarker = marker
        } else if (line == line.trimStart() &&
            (index == 0 || lines[index - 1].isBlank()) &&
            (index == lines.lastIndex || lines[index + 1].isBlank())
        ) {
            converted = convertBareImageLine(line.trimEnd()) ?: line
        }
        out.append(converted)
        if (index != lines.lastIndex) out.append('\n')
    }
    return out.toString()
}

private fun convertBareImageLine(line: String): String? {
    BareImageTitleLine.matchEntire(line)?.let { match ->
        val url = match.groupValues[1]
        val title = match.groupValues[2].replace('"', '\'')
        return "![${imageAltFromUrl(url)}]($url \"$title\")"
    }
    BareLinkedImageLine.matchEntire(line)?.let { match ->
        val url = match.groupValues[1]
        val target = match.groupValues[2]
        if (target.startsWith("javascript:", ignoreCase = true)) return null
        return "[![${imageAltFromUrl(url)}]($url)]($target)"
    }
    BareImageLine.matchEntire(line)?.let { match ->
        val url = match.groupValues[1]
        return "![${imageAltFromUrl(url)}]($url)"
    }
    return null
}

private fun imageAltFromUrl(url: String): String {
    val file = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val name = file.substringBeforeLast('.', file)
    val decoded = runCatching { URLDecoder.decode(name, "UTF-8") }.getOrDefault(name)
    return decoded
        .replace('[', ' ')
        .replace(']', ' ')
        .replace('"', ' ')
        .trim()
        .ifEmpty { "图片" }
}

private fun isTableRow(line: String): Boolean = line.contains('|')

private fun isTableDivider(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains('-')) return false
    val cells = trimmed.trim('|').split('|')
    if (cells.isEmpty()) return false
    return cells.all { cell ->
        val value = cell.trim()
        value.matches(TableDividerCell)
    }
}


    /**
     * 单文件 HTML：KaTeX CSS（字体转 data URI）、KaTeX JS、highlight.js 和样式
     * 全部内联，正文中的换行转成 `&#10;`，最终源码压缩为一行。
     */
    fun renderSingleFile(
        context: Context,
        markdown: String,
        style: MarkdownStyle,
        dark: Boolean,
        embedRemoteImages: Boolean = false,
        onProgress: ((job: String, detail: String, progress: Float?) -> Unit)? = null,
    ): String {
        onProgress?.invoke("解析 Markdown", "正在把 Markdown 转成 HTML…", null)
        var body = renderBody(context, markdown)
        if (embedRemoteImages) {
            onProgress?.invoke("处理远程图片", "正在准备下载图片并转为 Base64…", null)
            body = embedRemoteImagesInHtml(body, onProgress)
        }
        onProgress?.invoke("内联资源", "正在内联 KaTeX 字体、样式和代码高亮…", null)
        body = body
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\n", "&#10;")
        val markdownCss = minifyCss(asset(context, "markdown/markdown.css"))
        val katexCss = katexInlineCss(context)
        val katexJs = asset(context, "markdown/katex/katex.min.js")
        val highlight = highlightInlineBase64(context)
        val bodyClass = "theme-${style.id}" + if (dark) " dark" else ""
        return buildString {
            append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
            append("<title>Markdown</title><style>")
            append(katexCss)
            append(markdownCss)
            append("</style></head><body class=\"")
            append(bodyClass)
            append("\"><article class=\"markdown-body\">")
            append(body)
            append("</article><script>")
            append(katexJs)
            append("</script><script>eval(atob(\"")
            append(highlight)
            append("\"))</script><script>")
            append(SingleFileDecorateJs)
            append("</script></body></html>")
        }.also {
            onProgress?.invoke("生成 HTML", "单文件 HTML 已生成…", null)
        }
    }

    private const val MAX_EMBEDDED_IMAGE_BYTES = 8 * 1024 * 1024

    private fun embedRemoteImagesInHtml(
        html: String,
        onProgress: ((job: String, detail: String, progress: Float?) -> Unit)?,
    ): String {
        val cache = HashMap<String, String?>()
        val imageRegex = Regex(
            """(<img\b[^>]*\bsrc=")(https?://[^"]+)(")""",
            RegexOption.IGNORE_CASE,
        )
        val urls = imageRegex.findAll(html)
            .map { it.groupValues[2] }
            .distinct()
            .toList()
        urls.forEachIndexed { index, src ->
            onProgress?.invoke(
                "下载远程图片",
                "第 ${index + 1}/${urls.size} 张：${src.take(100)}",
                if (urls.isEmpty()) null else index.toFloat() / urls.size,
            )
            cache[src] = fetchImageAsDataUri(src)
        }
        return imageRegex.replace(html) { match ->
            val src = match.groupValues[2]
            val data = if (cache.containsKey(src)) {
                cache[src]
            } else {
                fetchImageAsDataUri(src).also { cache[src] = it }
            }
            if (data == null) {
                match.value
            } else {
                match.groupValues[1] + data + match.groupValues[3]
            }
        }
    }

    private fun fetchImageAsDataUri(src: String): String? {
        val url = try {
            URL(src.replace("&amp;", "&"))
        } catch (e: Exception) {
            return null
        }
        if (url.protocol != "http" && url.protocol != "https") return null
        var connection: HttpURLConnection? = null
        return try {
            val conn = url.openConnection() as? HttpURLConnection ?: return null
            connection = conn
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "toTool Markdown export")
            val code = conn.responseCode
            if (code !in 200..299) return null
            val rawContentType = conn.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
            val mime = when {
                rawContentType == null -> imageMimeFromPath(url.path)
                rawContentType.startsWith("image/") -> rawContentType
                else -> null
            } ?: return null
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            val input = conn.inputStream
            input.use { stream ->
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_EMBEDDED_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
            }
            val base64 = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            "data:$mime;base64,$base64"
        } catch (e: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun imageMimeFromPath(path: String): String? =
        when (path.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "avif" -> "image/avif"
            "ico" -> "image/x-icon"
            else -> null
        }

    private val SingleFileDecorateJs: String =
        "(function(){" +
            "document.querySelectorAll('[data-tex]').forEach(function(n){var t=n.getAttribute('data-tex')||'';" +
            "try{if(window.katex){katex.render(t,n,{displayMode:n.classList.contains('math-display'),throwOnError:false,strict:false})}else{n.textContent=t}}" +
            "catch(e){n.textContent=t}});" +
            "try{if(window.hljs)hljs.highlightAll()}catch(e){}" +
            "try{document.querySelectorAll('li > input[type=\"checkbox\"]').forEach(function(b){if(b.parentElement){b.parentElement.classList.add('task-list-item');" +
            "if(b.parentElement.parentElement)b.parentElement.parentElement.classList.add('task-list')}})}catch(e){}" +
            "})();"

    private fun minifyCss(css: String): String = css
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun katexInlineCss(context: Context): String {
        synchronized(assetCache) {
            inlineKatexCssCache?.let { return it }
        }
        var css = asset(context, "markdown/katex/katex.min.css")
        css = Regex("""url\(fonts/(KaTeX_[^)]+\.woff2)\)""").replace(css) { match ->
            val name = match.groupValues[1]
            val bytes = context.assets.open("markdown/katex/fonts/$name").readBytes()
            "url(\"data:font/woff2;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}\")"
        }
        css = css.replace(
            Regex(""",url\(fonts/KaTeX_[^)]+\.(?:woff|ttf)\)\s*format\(["'](?:woff|truetype)["']\)"""),
            "",
        )
        css = css.trim()
        synchronized(assetCache) {
            inlineKatexCssCache = css
        }
        return css
    }

    private fun highlightInlineBase64(context: Context): String {
        synchronized(assetCache) {
            highlightBase64Cache?.let { return it }
        }
        val encoded = Base64.encodeToString(
            asset(context, "markdown/highlight.min.js").toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        synchronized(assetCache) {
            highlightBase64Cache = encoded
        }
        return encoded
    }

    private fun renderBody(context: Context, markdown: String): String {
        return if (markdown.isBlank()) {
            ""
        } else {
            val extensions: List<Extension> = listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
                AutolinkExtension.create(),
            )
            val parser = Parser.builder().extensions(extensions).build()
            val renderer = HtmlRenderer.builder()
                .extensions(extensions)
                .escapeHtml(true)
                .sanitizeUrls(true)
                .build()
            val normalized = normalizeBareImageUrls(normalizeTables(markdown))
            val mathMarkers = normalized.indexOf('$') >= 0 ||
                normalized.contains("\\(") || normalized.contains("\\[")
            val mathProtection = if (mathMarkers) {
                protectMath(normalized)
            } else {
                MathProtection(normalized, emptyList(), emptyList())
            }
            val mathPrepared = mathProtection.text
            val hasRawTable = mathPrepared.contains("<table", ignoreCase = true)
            val (tablePrepared, tables) = if (hasRawTable) {
                protectRawTables(mathPrepared)
            } else {
                mathPrepared to emptyList()
            }
            val (prepared, escapes) = if ('\\' in tablePrepared) {
                protectEscapes(tablePrepared)
            } else {
                tablePrepared to emptyList()
            }
            var rendered = renderer.render(parser.parse(prepared))
            if (tables.isNotEmpty()) {
                rendered = RawTableTokenRegex.replace(rendered) { match ->
                    val index = (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull()
                    val table = index?.let(tables::getOrNull)
                    table ?: match.value
                }
            }
            restoreEscapes(rendered, escapes)
            restoreLiterals(rendered, mathProtection.literals)
            restoreMath(rendered, mathProtection.snippets)
        }
    }

    private fun asset(context: Context, name: String): String {
        synchronized(assetCache) {
            assetCache[name]?.let { return it }
        }
        val text = context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
        synchronized(assetCache) {
            assetCache[name] = text
        }
        return text
    }
}
