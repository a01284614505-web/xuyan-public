package me.rerere.rikkahub.service

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatDiagnosticTest {
    @Test fun diagnosticsExcludeMessagesCausesAndSuppressedDetails() {
        val error = IllegalStateException("private prompt", Exception("https://example.invalid/?key=fixture"))
        error.addSuppressed(Exception("private path"))
        assertEquals("runTurn (IllegalStateException)", chatDiagnostic("runTurn", error))
    }
}
