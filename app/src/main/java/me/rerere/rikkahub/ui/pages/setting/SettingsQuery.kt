package me.rerere.rikkahub.ui.pages.setting

private val whitespace = Regex("[\\s\\p{Z}]+")

internal class SettingsQuery(input: String) {
    private val terms = input.split(whitespace).filter { it.isNotBlank() }
    val isBlank: Boolean get() = terms.isEmpty()

    fun matches(vararg fields: String): Boolean =
        terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
}
