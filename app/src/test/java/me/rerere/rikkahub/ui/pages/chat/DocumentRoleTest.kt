package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpProfile
import me.rerere.rikkahub.data.rp.basicRpPreset
import org.junit.Test

class DocumentRoleTest {
    @Test fun onlyDescriptionChanges() {
        val profile = RpProfile("reader", "hero", "old", "quiet", "home", "student")
        val original = RpConfig(true, basicRpPreset(), profile, requestBudgetOverride = 8192)
        val changed = original.withDocumentDescription("new")
        check(changed == original.copy(profile = profile.copy(description = "new")))
        check(original.profile.description == "old")
    }
}
