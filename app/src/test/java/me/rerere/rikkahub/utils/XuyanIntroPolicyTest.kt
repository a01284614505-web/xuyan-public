package me.rerere.rikkahub.utils

import org.junit.Assert.*
import org.junit.Test

class XuyanIntroPolicyTest {
    private fun source(
        supported: Boolean = true,
        enabled: Boolean = true,
        explicit: Boolean = false,
        repository: String? = null,
        privateCredential: Boolean = false,
    ) = resolveInitialUpdateSource(supported, enabled, explicit, repository, privateCredential)

    @Test fun untouchedRpPlayStartsOnOfficialPublicSource() {
        assertEquals(InitialUpdateSource(true, XUYAN_PUBLIC_REPOSITORY), source())
        assertEquals("a01284614505-web/xuyan-public", XUYAN_PUBLIC_REPOSITORY)
    }

    @Test fun unsupportedAndDisabledInstallationsStayDisabled() {
        assertEquals(InitialUpdateSource(false, null), source(supported = false))
        assertEquals(InitialUpdateSource(false, null), source(enabled = false, explicit = true))
        assertEquals(InitialUpdateSource(false, "owner/repo"),
            source(enabled = false, explicit = true, repository = "owner/repo"))
    }

    @Test fun explicitPublicRepositoryWinsEvenWhenOldCredentialRemains() {
        assertEquals(InitialUpdateSource(true, "owner/repo"),
            source(explicit = true, repository = "https://github.com/owner/repo/releases", privateCredential = true))
        assertEquals(InitialUpdateSource(false, null),
            source(repository = "https://evil.test/owner/repo", privateCredential = true))
    }

    @Test fun existingPrivateCredentialAndExplicitMissingCredentialNeverAutoSwitch() {
        assertEquals(InitialUpdateSource(true, null), source(privateCredential = true))
        assertEquals(InitialUpdateSource(true, null), source(explicit = true, privateCredential = true))
        assertEquals(InitialUpdateSource(false, null), source(explicit = true))
    }

    @Test fun introOfferedOnceFor205OrLaterButNotOtherBuilds() {
        assertFalse(shouldOfferXuyanIntro(true, 204, 0))
        assertFalse(shouldOfferXuyanIntro(false, 205, 0))
        assertTrue(shouldOfferXuyanIntro(true, 205, 0))
        assertFalse(shouldOfferXuyanIntro(true, 205, XUYAN_INTRO_REVISION))
        assertFalse(shouldOfferXuyanIntro(true, 206, XUYAN_INTRO_REVISION))
    }
}
