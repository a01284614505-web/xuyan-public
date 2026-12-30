package me.rerere.rikkahub.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ForkCopiesTest {
    @Test fun failuresAndCancellationOnlyReleaseOwnedUncommittedFiles() = runTest {
        for (failure in listOf(CancellationException(), IllegalStateException())) {
            for (committed in listOf(false, true)) {
                val files = mutableSetOf("source", "shared")
                val result = runCatching {
                    withForkCopies(cleanup = { files.removeAll(it) }) { copies ->
                        for (file in listOf("first", "second")) {
                            files.add(file)
                            copies.created(file)
                        }
                        if (committed) copies.commit()
                        throw failure
                    }
                }
                assertSame(failure, result.exceptionOrNull())
                val expected = setOf("source", "shared") + if (committed) setOf("first", "second") else emptySet()
                assertEquals(expected, files)
            }
        }
    }
}
