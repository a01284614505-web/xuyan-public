package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.*
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.components.message.coalesceMarkdownDisplayParts
import me.rerere.rikkahub.ui.components.message.splitMarkdownParagraphs
import org.junit.Test

class MarkdownExtensionsTest {
    @Test fun githubFiveTypesRenderIndependentPanels() {
        val raw = "first\n" + listOf("NOTE","TIP","IMPORTANT","WARNING","CAUTION")
            .joinToString("\n\n") { "> [!$it]\n> **body $it**" } + "\n\nlast"
        val blocks = MarkdownExtensions.blocks(raw)
        val panels = blocks.filterIsInstance<MarkdownExtensions.Block.Panel>()
        assertEquals(5, panels.size)
        assertEquals(MarkdownExtensions.Tone.entries.take(5), panels.map { MarkdownExtensions.style(it.type).tone })
        assertTrue(panels.all { it.body.startsWith("**") && it.fold == MarkdownExtensions.Fold.NONE })
        assertTrue((blocks.first() as MarkdownExtensions.Block.Plain).text.contains("first"))
        assertTrue((blocks.last() as MarkdownExtensions.Block.Plain).text.contains("last"))
    }

    @Test fun obsidianAliasesCustomTitleAndOpenClosedDefaults() {
        val panels = MarkdownExtensions.blocks("> [!tldr]- A **custom** title\n> details\n> > [!check]+ Nested\n> > content\n\n> [!unknown-type]+ Another\n> text")
            .filterIsInstance<MarkdownExtensions.Block.Panel>()
        assertEquals(MarkdownExtensions.Fold.CLOSED, panels[0].fold)
        assertEquals("A **custom** title", panels[0].title)
        assertEquals(MarkdownExtensions.Tone.NOTE, MarkdownExtensions.style(panels[0].type).tone)
        val nested = MarkdownExtensions.blocks(panels[0].body).filterIsInstance<MarkdownExtensions.Block.Panel>().single()
        assertEquals(MarkdownExtensions.Fold.OPEN, nested.fold)
        assertEquals(MarkdownExtensions.Tone.SUCCESS, MarkdownExtensions.style(nested.type).tone)
        assertEquals(MarkdownExtensions.Tone.NEUTRAL, MarkdownExtensions.style(panels[1].type).tone)
    }

    @Test fun aliasesMapToExpectedTones() {
        val cases = mapOf("abstract" to MarkdownExtensions.Tone.NOTE, "hint" to MarkdownExtensions.Tone.TIP,
            "done" to MarkdownExtensions.Tone.SUCCESS, "faq" to MarkdownExtensions.Tone.QUESTION,
            "attention" to MarkdownExtensions.Tone.WARNING, "caution" to MarkdownExtensions.Tone.WARNING, "missing" to MarkdownExtensions.Tone.CAUTION,
            "error" to MarkdownExtensions.Tone.CAUTION, "cite" to MarkdownExtensions.Tone.QUOTE,
            "example" to MarkdownExtensions.Tone.EXAMPLE)
        cases.forEach { (key, tone) -> assertEquals(key, tone, MarkdownExtensions.style(key).tone) }
    }

    @Test fun vuePressNestedAndUnclosedRetainBodyAndFollowingText() {
        val raw = ":::: warning Danger\nintro\n::: details Foldable\n> [!TIP]\n> inside\n:::\nend\n::::\nAfter"
        val panels = MarkdownExtensions.blocks(raw)
        val outer = panels.filterIsInstance<MarkdownExtensions.Block.Panel>().single()
        assertFalse(outer.incomplete)
        val nested = MarkdownExtensions.blocks(outer.body).filterIsInstance<MarkdownExtensions.Block.Panel>().single()
        assertEquals(MarkdownExtensions.Fold.CLOSED, nested.fold)
        assertEquals("inside", MarkdownExtensions.blocks(nested.body).filterIsInstance<MarkdownExtensions.Block.Panel>().single().body)
        assertEquals("After", (panels.last() as MarkdownExtensions.Block.Plain).text)
        val incomplete = MarkdownExtensions.blocks("::: note Later\nstill streaming").filterIsInstance<MarkdownExtensions.Block.Panel>().single()
        assertTrue(incomplete.incomplete)
        assertEquals("still streaming", incomplete.body)
        val complete = MarkdownExtensions.blocks("::: note Later\nstill streaming\n:::\nnext")
        assertFalse(complete.filterIsInstance<MarkdownExtensions.Block.Panel>().single().incomplete)
    }

    @Test fun ordinaryQuoteAndEmbeddedHtmlArePreservedUntilTheirOwnRenderBoundary() {
        val raw = "> normal quote\n> **bold**\n\n<details>\n<summary>A</summary>\n::: note Nested in HTML\ntext\n:::\n</details>\n\n> [!NOTE]\n> independent"
        val nodes = MarkdownExtensions.blocks(raw)
        assertTrue(nodes.filterIsInstance<MarkdownExtensions.Block.Plain>().first().text.contains("<details>"))
        assertEquals(1, nodes.filterIsInstance<MarkdownExtensions.Block.Panel>().size)
    }

    @Test fun quotedOrdinaryParentCanContainNestedPanel() {
        val raw = "> ordinary\n> > [!NOTE]\n> > nested"
        val outer = MarkdownExtensions.blocks(raw).filterIsInstance<MarkdownExtensions.Block.Quote>().single()
        assertTrue(outer.body.startsWith("ordinary"))
        assertEquals("nested", MarkdownExtensions.blocks(outer.body).filterIsInstance<MarkdownExtensions.Block.Panel>().single().body)
    }

    @Test fun fencedAndIndentedLiteralsCannotCreateAlertsOrContainers() {
        val raw = "~~~md\n> [!NOTE]\n::: tip\n:::\n~~~\n\n    ::: warning\n\nactual"
        assertTrue(MarkdownExtensions.blocks(raw).all { it is MarkdownExtensions.Block.Plain })
        val nested = "::: warning\n~~~md\n:::\n~~~\nbody\n:::\nlast"
        assertTrue(MarkdownExtensions.blocks(nested).filterIsInstance<MarkdownExtensions.Block.Panel>().single().body.contains("body"))
    }

    @Test fun footnotesResolveForwardRepeatedAndMultipleParagraphs() {
        val raw = "first[^beta], then[^alpha]; again[^beta].\n\n[^alpha]: A paragraph\n\n    - list\n    - list item\n\n[^beta]: B"
        val doc = MarkdownExtensions.document(raw,"fixture")
        assertEquals(listOf("beta","alpha"), doc.notes.map { it.label })
        assertEquals(listOf(1,2), doc.notes.first().references.map { it.occurrence })
        assertTrue(doc.notes.last().body.contains("\n\n- list"))
        assertEquals(3, doc.references.size)
        assertTrue(doc.body.contains("[1](https://xuyan-footnote.invalid/fixture/1/1)"))
        assertTrue(doc.body.contains("[1](https://xuyan-footnote.invalid/fixture/1/2)"))
        assertFalse(doc.body.contains("[^beta]:"))
    }

    @Test fun footnotesCanLiveInCalloutsAndReferenceEachOther() {
        val raw = "> [!NOTE]\n> within[^inside]\n> [^inside]: note with [^other]\n\n[^other]: second"
        val doc = MarkdownExtensions.document(raw,"nested")
        assertEquals(listOf("inside","other"), doc.notes.map { it.label })
        assertTrue(doc.notes.first().body.contains("https://xuyan-footnote.invalid/nested/2/1"))
        val panel = MarkdownExtensions.blocks(doc.body).filterIsInstance<MarkdownExtensions.Block.Panel>().single()
        assertTrue(panel.body.contains("/nested/1/1"))
    }

    @Test fun literalsLinksImagesEscapesAndHtmlAttributesNeverBecomeReferences() {
        val tick = '\u0060'
        val raw = "use[^id], $tick[^id]$tick, \\\\[^id], [label [^id]](https://example.invalid), ![alt [^id]](a.png), <span title='[^id]'>plain</span>\n" +
            "~~~md\n[^id]\n[^fake]: literal\n~~~\n\n[^id]: note"
        val doc = MarkdownExtensions.document(raw,"literal")
        // Only the actual visible reference and the doubly escaped reference are active.
        assertEquals(2, doc.references.size)
        assertTrue(doc.body.contains("$tick[^id]$tick"))
        assertTrue(doc.body.contains("title='[^id]'"))
        assertTrue(doc.body.contains("[label [^id]](https://example.invalid)"))
        assertTrue(doc.body.contains("[^fake]: literal"))
    }

    @Test fun escapedUnknownLabelsAndTwoDocumentsStayIndependent() {
        val raw = "a[^x] unknown[^missing] escaped\\[^x]\n\n[^X]: body"
        val a = MarkdownExtensions.document(raw,"messageA")
        val b = MarkdownExtensions.document(raw,"messageB")
        assertEquals(1, a.references.size)
        assertEquals(1, b.references.size)
        assertTrue(a.references.keys.none { it in b.references })
        assertTrue(a.body.contains("[^missing]"))
        assertTrue(a.body.contains("\\[^x]"))
        assertTrue(MarkdownExtensions.mayHaveExtensions(raw))
    }

    @Test fun bodyWithLargeUnicodeAndIdenticalPanelsPreservesOrder() {
        val long = "春🌸".repeat(25_000)
        val raw = "$long\n\n> [!NOTE]- Same\n> one\n\n> [!NOTE]- Same\n> two"
        val nodes = MarkdownExtensions.blocks(raw)
        assertTrue((nodes.first() as MarkdownExtensions.Block.Plain).text.startsWith(long))
        val panels = nodes.filterIsInstance<MarkdownExtensions.Block.Panel>()
        assertEquals(listOf("one","two"), panels.map { it.body })
        assertNotEquals(panels[0].offset,panels[1].offset)
    }
    @Test fun adjacentFootnotesDoNotBecomeReferenceLinks() {
        val source = "pair[^x][^x][^y]\n\n[^x]: A\n[^y]: B"
        val doc = MarkdownExtensions.document(source,"adjacent")
        assertEquals(3,doc.references.size)
        assertEquals(2,doc.notes.first().references.size)
    }
    @Test fun everyMetadataFreeTextCutPreservesSharedOrdinaryAndRpDocument() {
        val raw = "Narration [^ref]\n\n> [!NOTE]- title\n> body\n\n[^ref]: Definition"
        for (cut in 0..raw.length) for (rp in listOf(false, true)) {
            val original = listOf(UIMessagePart.Text(raw.substring(0, cut)), UIMessagePart.Text(raw.substring(cut)))
            val view = coalesceMarkdownDisplayParts(original, rp)
            val displayed = (view.single() as UIMessagePart.Text).text
            assertEquals(raw, displayed)
            assertEquals(1, MarkdownExtensions.document(displayed, "cut").notes.size)
            assertEquals(1, MarkdownExtensions.blocks(displayed).filterIsInstance<MarkdownExtensions.Block.Panel>().size)
            assertEquals(raw, original.joinToString("") { it.text })
        }
    }

    @Test fun noCrossingProviderMetadataAttachmentsOrOtherPartBoundaries() {
        val meta = kotlinx.serialization.json.JsonObject(mapOf("id" to kotlinx.serialization.json.JsonPrimitive(1)))
        val original = listOf(
            UIMessagePart.Text("first [^x]"),
            UIMessagePart.Image("fixture.png"),
            UIMessagePart.Text("[^x]: a"),
            UIMessagePart.Text("protected", metadata = meta),
            UIMessagePart.Text("> [!NOTE]\n> body"),
        )
        for (rp in listOf(false, true)) assertEquals(original, coalesceMarkdownDisplayParts(original, rp))
        val plain = listOf(UIMessagePart.Text("one"), UIMessagePart.Text("two"))
        assertEquals(plain, coalesceMarkdownDisplayParts(plain, false))
    }

    @Test fun splitBubblesKeepWholeExtensionDocumentButOrdinaryParagraphsStayIndependent() {
        val footnote = "Hello[^note]\n\n[^note]: First\n\n    Second"
        val callout = "::: note\nFirst\n\nSecond\n:::"
        assertEquals(listOf(footnote), splitMarkdownParagraphs(footnote))
        assertEquals(listOf(callout), splitMarkdownParagraphs(callout))
        assertEquals(listOf("First","Second"), splitMarkdownParagraphs("First\n\nSecond"))
    }

    @Test fun duplicateDefinitionsDoNotOverwriteOriginalAndReferenceScopeDoesNotLeak() {
        val raw = "first[^same]\n\n[^same]: original\n\n[^SAME]: duplicate"
        val doc = MarkdownExtensions.document(raw, "one")
        assertEquals("original", doc.notes.single().body)
        assertTrue(doc.body.contains("[^SAME]: duplicate"))
        val empty = MarkdownExtensions.document("first[^same]", "two")
        assertTrue(empty.notes.isEmpty())
        assertEquals("first[^same]", empty.body)
    }
    @Test fun inlineHtmlDisclosureRangeDoesNotFragmentNestedExtension() {
        val raw = "Narration <details><summary>More</summary>\n::: tip Inside\nBody\n:::\n</details>\n\n> [!NOTE]\n> Outside"
        val parsed = MarkdownExtensions.blocks(raw)
        assertEquals(1, parsed.filterIsInstance<MarkdownExtensions.Block.Panel>().size)
        assertTrue(parsed.filterIsInstance<MarkdownExtensions.Block.Plain>().first().text.contains("::: tip Inside"))
    }

    @Test fun reservedFootnoteHostCannotBeAnOrdinaryExternalLink() {
        assertTrue(isFootnoteAnchor("https://xuyan-footnote.invalid/fixture/1/1"))
        assertTrue(isFootnoteAnchor("http://XUYAN-FOOTNOTE.INVALID/forged"))
        assertFalse(isFootnoteAnchor("https://xuyan-footnote.invalid.example.com/a"))
        assertFalse(isFootnoteAnchor("https://example.com/xuyan-footnote.invalid"))
    }
}
