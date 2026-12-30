package me.rerere.rikkahub.ui.pages.chat

import java.io.ByteArrayOutputStream

internal fun verifyPortraitConfig() {
    val initial = PortraitConfig()
    check(!initial.enabled && initial.selected == 0)
    val happy = initial.copy(enabled = true, selected = 1).rename(" 笑 ")
    check(happy.labels == listOf("平静", "笑", "伤心", "生气"))
    check(happy.copy(selected = 3).labels[1] == "笑" && initial.labels[1] == "开心")
    // The same predicate gates the rendered chat header, not just the settings toggle.
    check(portraitDisplay(true, null, false, false) == PortraitDisplay.Hidden)
    check(portraitDisplay(true, initial, false, false) == PortraitDisplay.Hidden)
    check(portraitDisplay(true, initial, true, false) == PortraitDisplay.Hidden)
    check(portraitDisplay(false, happy, true, false) == PortraitDisplay.Hidden)
    check(portraitDisplay(true, happy, false, false) == PortraitDisplay.Hidden)
    check(portraitDisplay(true, happy, true, false) == PortraitDisplay.Expanded)
    check(portraitDisplay(true, happy, true, true) == PortraitDisplay.Collapsed)
    val off = happy.copy(enabled = false)
    val restored = PortraitConfig.read(ByteArrayOutputStream().also(off::write).toByteArray().inputStream())
    check(restored.copy(enabled = true) == happy) // same legacy bytes/labels/slot after re-enable
    check(portraitDisplay(true, restored, true, false) == PortraitDisplay.Hidden)
    val bytes = ByteArrayOutputStream().also(happy::write).toByteArray()
    check(PortraitConfig.read(bytes.inputStream()) == happy)
    bytes[1] = 4
    check(runCatching { PortraitConfig.read(bytes.inputStream()) }.isFailure)
    for (bad in listOf("", "  ", "a\nb", "x".repeat(17))) check(runCatching { happy.rename(bad) }.isFailure)
    val key = portraitKey("a", "bc", "../")
    check(key.matches(Regex("[a-f0-9]{64}")))
    check(key != portraitKey("ab", "c", "../"))
    check(key != portraitKey("b", "bc", "../"))
    check(key != portraitKey("a", "b", "../"))
    check(key != portraitKey("a", "bc", "other"))
    for (mime in listOf("image/png", "image/jpeg", "image/webp")) {
        check(validPortrait(mime, 4000, 2000, portraitLimit))
    }
    check(!validPortrait("image/svg+xml", 1, 1, 1))
    check(!validPortrait(null, 1, 1, 1))
    check(!validPortrait("image/png", 0, 1, 1))
    check(!validPortrait("image/png", 4097, 1, 1))
    check(!validPortrait("image/png", 4000, 2001, 1))
    check(!validPortrait("image/png", 1, 1, portraitLimit + 1))
    check(!validPortrait("image/png", 1, 1, 0))
}
