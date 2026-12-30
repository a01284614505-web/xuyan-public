package me.rerere.rikkahub.data.plugin

import org.junit.Test

class DocumentPluginTest {
    @Test fun manifest() {
        val value = DocumentPlugin.MANIFEST
        check(DocumentPlugin.install(value.byteInputStream()) == DocumentPlugin.State.ENABLED)
        for (bad in listOf(
            value.replace("1", "2"),
            value.replace("document.convert", "unknown"),
            value.replace("read-selected", "network"),
            value.dropLast(1) + ""","url":"https://invalid"}""",
            value + " ".repeat(4096),
        )) {
            check(runCatching { DocumentPlugin.install(bad.byteInputStream()) }.isFailure)
        }
    }

    @Test fun draft() {
        check(DocumentPlugin.applyDraft("before", "{{user}}", false) == "before\n\n{{user}}")
        check(DocumentPlugin.applyDraft("before", "after", true) == "after")
        check(runCatching { DocumentPlugin.applyDraft("before", "", true) }.isFailure)
    }
}
