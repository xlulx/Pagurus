package io.github.xlulx.pagurus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.components.CurrentComponentsBridge
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCode
import com.mikepenz.markdown.compose.elements.MarkdownText
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.elements.MarkdownCheckBox
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import com.mikepenz.markdown.model.rememberStreamingMarkdownState
import io.github.xlulx.pagurus.R
import kotlinx.coroutines.delay
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import kotlin.math.roundToInt

/** While [streaming], a steady reveal with the newest characters fading in; finished replies are parsed once. */
@Composable
fun MarkdownReply(text: String, streaming: Boolean, modifier: Modifier = Modifier) {
    val revealed = rememberRevealedText(text, streaming)
    // The reveal goes on after the stream ends, until it has caught up and the last characters have faded in.
    val finished = !streaming && revealed.text.length >= text.length && revealed.fading == 0
    Box(modifier) {
        if (finished) {
            val style = replyStyle()
            val parsed = remember(text) { ReplyCache.parsed(text) }
            Markdown(state = parsed, colors = style.colors, typography = style.typography, components = style.components)
        } else {
            val fading = rememberUpdatedState(revealed.fading)
            val style = replyStyle(fading)
            val streamingState = rememberStreamingMarkdownState()
            val latest by rememberUpdatedState(revealed.text)
            LaunchedEffect(streamingState) {
                // One collector, so chunks are appended in order; only what is new is parsed.
                snapshotFlow { latest }.collect { shown ->
                    val have = streamingState.content.length
                    if (shown.length > have) streamingState.append(shown.substring(have))
                }
            }
            Markdown(
                streamingMarkdownState = streamingState,
                colors = style.colors,
                typography = style.typography,
                components = style.components,
            )
        }
    }
}

private class ReplyStyle(val colors: MarkdownColors, val typography: MarkdownTypography, val components: MarkdownComponents)

@Composable
private fun replyStyle(fading: androidx.compose.runtime.State<Int>? = null): ReplyStyle {
    val type = MaterialTheme.typography
    val body = type.bodyMedium
    val colors = MaterialTheme.colorScheme
    return ReplyStyle(
        colors = markdownColor(
            text = colors.onSurface,
            // Code fences draw their own box with a header; the library's own stays transparent.
            codeBackground = Color.Transparent,
            inlineCodeBackground = colors.surfaceContainerHighest,
        ),
        typography = markdownTypography(
            h1 = type.titleLarge,
            h2 = type.titleMedium,
            h3 = type.titleSmall,
            h4 = body.copy(fontWeight = FontWeight.SemiBold),
            h5 = body.copy(fontWeight = FontWeight.SemiBold),
            h6 = body.copy(fontWeight = FontWeight.SemiBold),
            text = body,
            paragraph = body,
            ordered = body,
            bullet = body,
            list = body,
            table = body,
            quote = body.copy(color = colors.onSurfaceVariant),
            code = type.bodySmall.copy(fontFamily = FontFamily.Monospace),
            inlineCode = body.copy(fontFamily = FontFamily.Monospace),
            textLink = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)),
        ),
        components = markdownComponents(
            codeFence = { CodeFence(it.content, it.node, it.typography.code) },
            codeBlock = { model ->
                MarkdownCodeBlock(model.content, model.node, model.typography.code) { code, language, style ->
                    CodeBox(code, language) { MarkdownHighlightedCode(code, language, style) }
                }
            },
            checkbox = { MarkdownCheckBox(it.content, it.node, it.typography.text) },
            image = { Text(it.node.getTextInNode(it.content).toString(), style = body) },
            paragraph = if (fading == null) CurrentComponentsBridge.paragraph else { model -> FadingParagraph(model, fading) },
        ),
    )
}

@Composable
private fun FadingParagraph(model: MarkdownComponentModel, fading: androidx.compose.runtime.State<Int>) {
    val style = model.typography.paragraph
    val settings = annotatorSettings()
    val text = remember(model.node, model.content, style) {
        buildAnnotatedString {
            pushStyle(style.toSpanStyle())
            buildMarkdownAnnotatedString(content = model.content, node = model.node, annotatorSettings = settings)
            pop()
        }
    }
    // Only the paragraph the text ends in is still coming in.
    val atEnd = model.content.length - model.node.endOffset <= 2
    val shown = if (atEnd) fadeEnd(text, fading.value, MaterialTheme.colorScheme.onSurface) else text
    MarkdownText(content = shown, node = model.node, style = style)
}

internal fun fadeEnd(text: AnnotatedString, count: Int, color: Color): AnnotatedString {
    val n = minOf(count, text.length)
    if (n <= 0) return text
    return buildAnnotatedString {
        append(text)
        for (i in 0 until n) {
            val index = text.length - n + i
            val alpha = 1f - (i + 1f) / (n + 1f)
            addStyle(SpanStyle(color = color.copy(alpha = alpha.coerceIn(0.08f, 1f))), index, index + 1)
        }
    }
}

internal object ReplyCache {
    private const val MAX_CACHED = 128

    private val parsed = object : LinkedHashMap<String, State>(MAX_CACHED, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, State>?) = size > MAX_CACHED
    }

    @Synchronized
    fun parsed(text: String): State = parsed.getOrPut(text) { parseMarkdown(text) }
}

@Immutable
internal data class Revealed(val text: String, val fading: Int)

/**
 * The shown part of [text]: a streaming reply starts empty and catches up steadily (at least
 * [MIN_CHARS_PER_SECOND], about [CATCH_UP_SECONDS] behind at most), whole words at a time; characters from the
 * last [FADE_SECONDS] are fading. Other text shows at once.
 */
@Composable
internal fun rememberRevealedText(text: String, streaming: Boolean): Revealed {
    var shown by remember { mutableStateOf(Revealed(if (streaming) "" else text, 0)) }
    // How long the shown text was at recent frames, to tell which characters are still fading in.
    // Kept across new text, which restarts the effect below many times a second.
    val history = remember { ArrayDeque<Pair<Long, Int>>() }
    LaunchedEffect(text) {
        // Not a continuation (e.g. the whole message replaced it): show it as it is.
        if (!text.startsWith(shown.text)) {
            history.clear()
            shown = Revealed(text, 0)
            return@LaunchedEffect
        }
        var last = withFrameNanos { it }
        if (history.isEmpty()) history.addLast(last to shown.text.length)
        while (true) {
            val now = withFrameNanos { it }
            val length = if (shown.text.length < text.length) nextRevealEnd(text, shown.text.length, (now - last) / 1e9) else text.length
            last = now
            history.addLast(now to length)
            // Keep the newest entry that is at least FADE_NANOS old: the length then has faded in by now.
            while (history.size > 1 && now - history[1].first >= FADE_NANOS) history.removeFirst()
            val fading = length - history.first().second
            shown = Revealed(text.substring(0, length), fading)
            if (length == text.length && fading == 0) break
        }
    }
    return shown
}

internal fun nextRevealEnd(text: String, from: Int, seconds: Double): Int {
    val backlog = text.length - from
    val perSecond = maxOf(MIN_CHARS_PER_SECOND, backlog / CATCH_UP_SECONDS)
    var end = from + maxOf(1, (perSecond * seconds).roundToInt())
    if (end >= text.length) return text.length
    val space = (end until minOf(text.length, end + WORD_LOOKAHEAD)).firstOrNull { text[it].isWhitespace() }
    if (space != null) end = space
    return end
}

private const val MIN_CHARS_PER_SECOND = 90.0
private const val CATCH_UP_SECONDS = 0.6
private const val WORD_LOOKAHEAD = 12
private const val FADE_SECONDS = 0.3
private const val FADE_NANOS = (FADE_SECONDS * 1e9).toLong()

@Composable
private fun CodeFence(content: String, node: ASTNode, style: TextStyle) {
    MarkdownCodeFence(content, node, style) { code, language, codeStyle ->
        CodeBox(code, language) { MarkdownHighlightedCode(code, language, codeStyle) }
    }
}

@Composable
private fun CodeBox(code: String, language: String?, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                language.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            CopyButton(code)
        }
        content()
    }
}

/** Android 13 and later confirm copies themselves; below that a toast does. */
@Composable
fun CopyButton(text: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MS)
            copied = false
        }
    }
    IconButton(
        onClick = {
            copyToClipboard(context, text)
            copied = true
        },
        modifier = modifier.size(36.dp),
    ) {
        Icon(
            painterResource(if (copied) R.drawable.ic_check else R.drawable.ic_content_copy),
            contentDescription = stringResource(if (copied) R.string.copied else R.string.copy),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

private fun copyToClipboard(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
    }
}

private const val COPIED_MS = 2_000L
