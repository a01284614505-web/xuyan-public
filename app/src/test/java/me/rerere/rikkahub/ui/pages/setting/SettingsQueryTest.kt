package me.rerere.rikkahub.ui.pages.setting

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsQueryTest {
    @Test
    fun clearingOrWhitespaceRestoresAllEntries() {
        for (text in listOf("", "  \t\n　")) {
            val query = SettingsQuery(text)
            assertTrue(query.isBlank)
            assertTrue(query.matches("Appearance"))
        }
    }

    @Test
    fun termsCanSpanFieldsInAnyOrder() {
        val query = SettingsQuery("  rP   助手　默认\tMODE ")
        assertFalse(query.isBlank)
        assertTrue(query.matches("助手与 RP", "default mode", "选择默认角色"))
        assertFalse(query.matches("助手与 RP", "default mode"))
        assertTrue(SettingsQuery("sSh  WORK").matches("工作區", "SSH workspace"))
        assertFalse(SettingsQuery("unknown").matches("SSH workspace"))
    }

    @Test
    fun budgetAndToolApprovalsAreDistinct() {
        val budget = "软预算 请求审批 soft budget request approval"
        val tools = "工具权限 工具审批 tool permissions approval"
        for (term in listOf("软预算", "budget APPROVAL")) {
            assertTrue(SettingsQuery(term).matches(budget))
            assertFalse(SettingsQuery(term).matches(tools))
        }
        for (term in listOf("工具权限", "工具 审批", "tool permission")) {
            assertTrue(SettingsQuery(term).matches(tools))
            assertFalse(SettingsQuery(term).matches(budget))
        }
    }
}
