package dev.aether.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val text: String) : MdBlock
    data class Bullets(val items: List<String>) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
}

fun parseMarkdown(source: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val paragraph = StringBuilder()
    val bullets = mutableListOf<String>()
    val code = StringBuilder()
    var language = ""
    var inCode = false

    fun flushParagraph() {
        if (paragraph.isNotBlank()) blocks += MdBlock.Paragraph(paragraph.toString().trim())
        paragraph.clear()
    }

    fun flushBullets() {
        if (bullets.isNotEmpty()) blocks += MdBlock.Bullets(bullets.toList())
        bullets.clear()
    }

    source.lineSequence().forEach { rawLine ->
        val line = rawLine.trimEnd()
        if (line.trimStart().startsWith("```")) {
            if (inCode) {
                blocks += MdBlock.Code(language, code.toString().trimEnd())
                code.clear()
                language = ""
                inCode = false
            } else {
                flushParagraph()
                flushBullets()
                language = line.trim().removePrefix("```").trim()
                inCode = true
            }
            return@forEach
        }

        if (inCode) {
            code.appendLine(line)
            return@forEach
        }

        when {
            line.isBlank() -> {
                flushParagraph()
                flushBullets()
            }
            line.startsWith("#") -> {
                flushParagraph()
                flushBullets()
                blocks += MdBlock.Heading(line.trimStart('#').trim())
            }
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> {
                flushParagraph()
                bullets += line.trimStart().removePrefix("- ").removePrefix("* ").trim()
            }
            else -> {
                flushBullets()
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(line.trim())
            }
        }
    }

    if (inCode && code.isNotBlank()) blocks += MdBlock.Code(language, code.toString().trimEnd())
    flushParagraph()
    flushBullets()
    return blocks
}

private fun inline(text: String, accent: Accent): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = TextPrimary)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i]); i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    withStyle(
                        SpanStyle(
                            fontFamily = CodeFont,
                            fontSize = 13.sp,
                            color = accent.primary,
                            background = accent.primary.copy(alpha = 0.12f),
                        ),
                    ) {
                        append(" " + text.substring(i + 1, end) + " ")
                    }
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }
            else -> {
                append(text[i]); i++
            }
        }
    }
}

/**
 * Renders assistant output: paragraphs, headings, bullet lists and fenced code
 * with a copy affordance. Deliberately small — no full CommonMark.
 */
@Composable
fun MarkdownText(
    source: String,
    accent: Accent,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val blocks = remember(source) { parseMarkdown(source) }
    val clipboard = LocalClipboardManager.current

    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Paragraph -> Text(
                        text = inline(block.text, accent),
                        style = MaterialTheme.typography.bodyLarge,
                        color = TextPrimary,
                    )

                    is MdBlock.Heading -> Text(
                        text = block.text,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )

                    is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        block.items.forEach { item ->
                            Row {
                                Text("·", color = accent.primary, style = MaterialTheme.typography.bodyLarge)
                                Spacer(Modifier.width(9.dp))
                                Text(
                                    text = inline(item, accent),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = TextPrimary,
                                )
                            }
                        }
                    }

                    is MdBlock.Code -> {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black.copy(alpha = 0.45f))
                                .border(1.dp, Line, RoundedCornerShape(16.dp)),
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" }.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextDim,
                                )
                                Spacer(Modifier.weight(1f))
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(Color.White.copy(alpha = 0.05f))
                                        .bounceClick { clipboard.setText(AnnotatedString(block.code)) }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy code",
                                        tint = TextMuted,
                                        modifier = Modifier.width(13.dp).height(13.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text("Copy", fontSize = 10.sp, color = TextMuted)
                                }
                            }
                            Text(
                                text = block.code,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                fontFamily = CodeFont,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp,
                                color = Color(0xFFCBD5F0),
                            )
                        }
                    }
                }
            }
        }
    }
}
