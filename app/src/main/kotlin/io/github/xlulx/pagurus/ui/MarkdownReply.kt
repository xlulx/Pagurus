package io.github.xlulx.pagurus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownHighlightedCode
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.elements.MarkdownCheckBox
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownState
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.xlulx.pagurus.R
import kotlinx.coroutines.delay
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode

/**
 * An assistant reply as Markdown: text styles sized for a chat, code blocks
 * with their language, a copy button and syntax highlighting, tables that
 * scroll sideways. Images are not loaded: their Markdown shows as text.
 * Links open in the device's browser. While [streaming], the text is
 * redrawn at most a few times a second.
 */
@Composable
fun MarkdownReply(text: String, streaming: Boolean, modifier: Modifier = Modifier) {
    val shown = throttled(text, streaming)
    val type = MaterialTheme.typography
    val body = type.bodyMedium
    val colors = MaterialTheme.colorScheme
    Markdown(
        markdownState = rememberReplyState(shown),
        modifier = modifier,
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
        ),
    )
}

/**
 * The parsed reply. The first text is parsed in composition and every later
 * one keeps the last result on screen until it is parsed (retainState): an
 * empty frame in between would make the reply's height drop to nothing and
 * the chat jump on every update while it streams.
 */
@Composable
internal fun rememberReplyState(text: String): MarkdownState = rememberMarkdownState(text, retainState = true, immediate = true)

@Composable
private fun CodeFence(content: String, node: ASTNode, style: TextStyle) {
    MarkdownCodeFence(content, node, style) { code, language, codeStyle ->
        CodeBox(code, language) { MarkdownHighlightedCode(code, language, codeStyle) }
    }
}

/** A code block: the language and a copy button on top, then the code, which scrolls sideways. */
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

/**
 * Copies [text] to the clipboard; the icon turns into a check for two
 * seconds. Android 13 and later show their own confirmation, older versions
 * get a short "Copied" message.
 */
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

/** [text], but while [streaming] only updated every [STREAM_REDRAW_MS]; the final text shows at once. */
@Composable
private fun throttled(text: String, streaming: Boolean): String {
    if (!streaming) return text
    val latest by rememberUpdatedState(text)
    var shown by remember { mutableStateOf(text) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(STREAM_REDRAW_MS)
            shown = latest
        }
    }
    return shown
}

private const val COPIED_MS = 2_000L
private const val STREAM_REDRAW_MS = 200L
