@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.bettertext.markdown.MarkdownComponents
import me.rerere.bettertext.text.ComposableInline
import me.rerere.bettertext.text.InlineAlign
import java.net.URI
import java.util.UUID

/** One navigator belongs to one displayed message, never a global registry. */
internal class FootnoteNavigator(val document: MarkdownExtensions.Document) {
    val references = mutableMapOf<String, BringIntoViewRequester>()
    val notes = mutableMapOf<Int, BringIntoViewRequester>()
    val lastReference = mutableStateMapOf<Int, Int>()
    var unavailable by mutableStateOf(false)
        private set
    suspend fun open(reference: MarkdownExtensions.Reference) {
        lastReference[reference.number] = reference.occurrence
        jump(notes[reference.number])
    }
    suspend fun back(reference: MarkdownExtensions.Reference) {
        lastReference[reference.number] = reference.occurrence
        jump(references[reference.url])
    }
    private suspend fun jump(requester: BringIntoViewRequester?) {
        if (requester == null) { unavailable = true; return }
        try {
            requester.bringIntoView()
            unavailable = false
        } catch (e: CancellationException) { throw e }
        catch (_: IllegalStateException) { unavailable = true }
    }
}
internal val LocalFootnoteNavigator = staticCompositionLocalOf<FootnoteNavigator?> { null }
internal fun isFootnoteAnchor(url: String): Boolean =
    runCatching { URI(url).host.equals(MarkdownExtensions.ANCHOR_HOST, true) }.getOrDefault(false)

/** Preserve all existing app slots, including citation, image, code, LaTeX and table slots. */
@Composable
internal fun withFootnoteLinks(base: MarkdownComponents): MarkdownComponents {
    val nav = LocalFootnoteNavigator.current ?: return base
    return remember(base, nav) {
        MarkdownComponents(
            codeBlock = base.codeBlock,
            table = base.table,
            image = base.image,
            mathBlock = base.mathBlock,
            details = base.details,
            inlineMath = base.inlineMath,
            inlineLink = { link ->
                val reference = nav.document.references[link.destination]
                if (reference == null) base.inlineLink?.invoke(this, link)
                else ComposableInline(align = InlineAlign.Center) {
                    val requester = remember(reference.url) { BringIntoViewRequester() }
                    val scope = rememberCoroutineScope()
                    DisposableEffect(nav, reference.url, requester) {
                        nav.references[reference.url] = requester
                        onDispose { if (nav.references[reference.url] === requester) nav.references.remove(reference.url) }
                    }
                    Text(
                        text = "[${reference.number}]",
                        modifier = Modifier.bringIntoViewRequester(requester)
                            .clickable(role = Role.Button) { scope.launch { nav.open(reference) } }
                            .semantics { contentDescription = "跳转到脚注 ${reference.number}，引用 ${reference.occurrence}" }
                            .padding(horizontal = 2.dp),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            inlineCodePrefix = base.inlineCodePrefix,
            textDecorations = base.textDecorations,
        )
    }
}

/** Invoke ONCE around a message before native HTML/disclosure splitting. */
@Composable
internal fun MarkdownExtensionsHost(
    source: String,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    renderPlain: @Composable (String, Modifier) -> Unit,
) {
    val token = remember { UUID.randomUUID().toString() }
    val document = remember(source, token) { MarkdownExtensions.document(source, token) }
    // Rebind anchors when an edit changes definitions/references; no old document can be targeted.
    val nav = remember(document.notes, document.references) { FootnoteNavigator(document) }
    CompositionLocalProvider(LocalFootnoteNavigator provides nav.takeIf { document.notes.isNotEmpty() }) {
        if (document.notes.isEmpty()) {
            MarkdownExtensionBlocks(document.body, modifier, streaming, renderPlain)
        } else Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MarkdownExtensionBlocks(document.body, Modifier.fillMaxWidth(), streaming, renderPlain)
            HorizontalDivider()
            Text("脚注", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            for (note in document.notes) key(note.number, note.label) {
                FootnoteEntry(note, nav, streaming, renderPlain)
            }
            if (nav.unavailable) Text("引用位置暂未显示，请展开对应折叠区域后重试。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Recursion is also used for the body of a native HTML <details>. It does not create a new footnote scope. */
@Composable
internal fun MarkdownExtensionBlocks(
    source: String,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    renderPlain: @Composable (String, Modifier) -> Unit,
    depth: Int = 0,
) {
    val blocks = remember(source, depth) { MarkdownExtensions.blocks(source, depth) }
    if (blocks.all { it is MarkdownExtensions.Block.Plain }) {
        renderPlain(source, modifier)
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (block in blocks) when (block) {
            is MarkdownExtensions.Block.Plain -> if (block.text.isNotBlank()) {
                key(block.offset) { renderPlain(block.text, Modifier.fillMaxWidth()) }
            }
            is MarkdownExtensions.Block.Quote -> key(block.offset) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    MarkdownExtensionBlocks(block.body, Modifier.fillMaxWidth().padding(6.dp), streaming, renderPlain, depth + 1)
                }
            }
            is MarkdownExtensions.Block.Panel -> key(block.offset, block.type, block.title, block.fold) {
                ExtensionPanel(block, streaming, renderPlain, depth)
            }
        }
    }
}

@Composable
private fun ExtensionPanel(
    block: MarkdownExtensions.Block.Panel,
    streaming: Boolean,
    renderPlain: @Composable (String, Modifier) -> Unit,
    depth: Int,
) {
    val design = MarkdownExtensions.style(block.type)
    val scheme = MaterialTheme.colorScheme
    val accent = when (design.tone) {
        MarkdownExtensions.Tone.NOTE -> scheme.primary
        MarkdownExtensions.Tone.TIP, MarkdownExtensions.Tone.SUCCESS -> scheme.tertiary
        MarkdownExtensions.Tone.IMPORTANT, MarkdownExtensions.Tone.EXAMPLE -> scheme.secondary
        MarkdownExtensions.Tone.WARNING -> if (scheme.surface.luminance() < 0.4f) Color(0xFFFFC86B) else Color(0xFF946200)
        MarkdownExtensions.Tone.CAUTION -> scheme.error
        MarkdownExtensions.Tone.QUESTION -> scheme.primary
        MarkdownExtensions.Tone.QUOTE, MarkdownExtensions.Tone.NEUTRAL -> scheme.outline
    }
    val glyph = when (design.tone) {
        MarkdownExtensions.Tone.NOTE -> "ⓘ"
        MarkdownExtensions.Tone.TIP -> "✦"
        MarkdownExtensions.Tone.IMPORTANT -> "!"
        MarkdownExtensions.Tone.WARNING -> "⚠"
        MarkdownExtensions.Tone.CAUTION -> "⊗"
        MarkdownExtensions.Tone.SUCCESS -> "✓"
        MarkdownExtensions.Tone.QUESTION -> "?"
        MarkdownExtensions.Tone.EXAMPLE -> "◇"
        MarkdownExtensions.Tone.QUOTE -> "❞"
        MarkdownExtensions.Tone.NEUTRAL -> "▸"
    }
    val foldable = block.fold != MarkdownExtensions.Fold.NONE
    var expanded by rememberSaveable(block.fold) { mutableStateOf(block.fold != MarkdownExtensions.Fold.CLOSED) }
    val pad = if (depth >= 4) 4.dp else 10.dp
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = lerp(scheme.surfaceContainerLow, accent, 0.10f),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
    ) {
        Column(Modifier.padding(pad), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val headerModifier = if (foldable) {
                Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
            } else Modifier.semantics { heading() }
            Row(headerModifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                Text(glyph, color = scheme.onSurface, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clearAndSetSemantics {})
                Column(Modifier.weight(1f)) {
                    ProvideTextStyle(MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)) {
                        renderPlain(block.title, Modifier.fillMaxWidth())
                    }
                }
                if (foldable) Text(if (expanded) "▾" else "▸", modifier = Modifier.clearAndSetSemantics {})
            }
            if (expanded) MarkdownExtensionBlocks(block.body, Modifier.fillMaxWidth(), streaming, renderPlain, depth + 1)
            if (block.incomplete) Text(if (streaming) "正在生成…" else "容器标记未闭合",
                style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FootnoteEntry(
    note: MarkdownExtensions.Note,
    nav: FootnoteNavigator,
    streaming: Boolean,
    renderPlain: @Composable (String, Modifier) -> Unit,
) {
    val requester = remember(note.number, nav) { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    DisposableEffect(nav, note.number, requester) {
        nav.notes[note.number] = requester
        onDispose { if (nav.notes[note.number] === requester) nav.notes.remove(note.number) }
    }
    val selected = nav.lastReference[note.number]?.let { ordinal -> note.references.firstOrNull { it.occurrence == ordinal } }
        ?: note.references.firstOrNull()
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(requester), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("[${note.number}] ${note.label}", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() })
        MarkdownExtensionBlocks(note.body, Modifier.fillMaxWidth(), streaming, renderPlain)
        if (selected != null) {
            TextButton(onClick = { scope.launch { nav.back(selected) } }) {
                Text("返回引用 ${selected.occurrence}/${note.references.size}")
            }
            if (note.references.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = selected.occurrence > 1, onClick = {
                        scope.launch { nav.back(note.references[selected.occurrence - 2]) }
                    }) { Text("上一个引用") }
                    TextButton(enabled = selected.occurrence < note.references.size, onClick = {
                        scope.launch { nav.back(note.references[selected.occurrence]) }
                    }) { Text("下一个引用") }
                }
            }
        }
    }
}


/** Enter both renderers recursively without creating another footnote document. */
@Composable
internal fun MarkdownRpExtensionLeaf(
    source: String,
    modifier: Modifier,
    streaming: Boolean,
    leaf: @Composable (String, Modifier) -> Unit,
    depth: Int = 0,
) {
    val nativeFoldNeeded = source.contains("<details", ignoreCase = true) &&
        (MarkdownExtensions.mayHaveExtensions(source) || LocalFootnoteNavigator.current != null)
    if (depth >= 16 || (!LocalRpReadableMarkup.current && !nativeFoldNeeded)) {
        leaf(source, modifier)
        return
    }
    val nested: @Composable (String, Modifier) -> Unit = { value, child ->
        MarkdownExtensionBlocks(value, child, streaming, { plain, pm ->
            MarkdownRpExtensionLeaf(plain, pm, streaming, leaf, depth + 1)
        }, depth + 1)
    }
    RpReadableContent(source, modifier, { value, child ->
        if (value == source) leaf(value, child) else nested(value, child)
    }, depth = depth, renderNested = nested)
}
