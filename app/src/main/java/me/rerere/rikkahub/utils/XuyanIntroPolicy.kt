package me.rerere.rikkahub.utils

const val XUYAN_PUBLIC_REPOSITORY = "a01284614505-web/xuyan-public"

internal data class InitialUpdateSource(val authorized: Boolean, val publicRepository: String?)

/** An untouched installation adopts the official public source, never the private token.
 * Existing enabled/disabled settings and explicit (even malformed) source choices stay intact.
 */
internal fun resolveInitialUpdateSource(
    supported: Boolean,
    enabled: Boolean,
    hasExplicitEnabled: Boolean,
    savedPublicRepositoryInput: String?,
    hasPrivateCredential: Boolean,
): InitialUpdateSource {
    val saved = savedPublicRepositoryInput?.let(::normalizePublicUpdateRepository)
    val untouched = !hasExplicitEnabled && savedPublicRepositoryInput == null && !hasPrivateCredential
    val chosenPublic = if (supported && enabled && untouched) XUYAN_PUBLIC_REPOSITORY else saved
    return InitialUpdateSource(
        authorized = supported && enabled && (chosenPublic != null ||
            (savedPublicRepositoryInput == null && hasPrivateCredential)),
        publicRepository = chosenPublic,
    )
}

internal const val XUYAN_INTRO_REVISION = 1

/** Revision is separate from versionCode: future versions do not repeat the same introduction. */
internal fun shouldOfferXuyanIntro(supported: Boolean, versionCode: Int, dismissedRevision: Int): Boolean =
    supported && versionCode >= 205 && dismissedRevision < XUYAN_INTRO_REVISION
