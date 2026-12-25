package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.core.MessageRole
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class RpMvuTest {
    private val initial = RpMvu.initialValues("""{
        // MVU legacy descriptor
        '角色': { 好感: [10, '缓慢变化'], 物品: [], },
        count: 1, enabled: true
    }""")
    private val config = RpConfig(enabled = true, extensions = RpExtensions(mvu = RpMvuOptions(true, initial)))
    private fun reply(body: String) = RpMvu.complete(config, UIMessage.assistant(body))
    private fun stat(replay: RpMvuReplay) = replay.currentData["stat_data"]!!.jsonObject

    @Test fun staticLegacyAndModernOperationsRetainPerFloorState() {
        val first = reply("""正文<UpdateVariable><Analysis>角色见面</Analysis>
            _.set('角色.好感', 0, 12); // legacy expected old ignored
            _.insert('角色.物品', '信');
            _.add('count', 2);
        </UpdateVariable>""")
        assertEquals("正文", first.toText())
        assertEquals(1, first.rpMvuUpdates.size)
        val next = reply("""后续<UpdateVariable><JSONPatch>[
            {"op":"delta","path":"/角色/好感","value":3},
            {"op":"add","path":"/角色/物品/-","value":"笔"},
            {"op":"replace","path":"/enabled","value":false}
        ]</JSONPatch></UpdateVariable>""")
        val history = listOf(UIMessage.user("你好"), first, UIMessage.user("继续"), next)
        val replay = RpMvu.replay(config, history)
        assertTrue(replay.warnings.toString(), replay.warnings.isEmpty())
        assertEquals("12", RpMvu.variable(replay.dataAtFloor(1)!!, "stat_data.角色.好感[0]"))
        assertEquals("15", RpMvu.variable(replay.currentData, "stat_data.角色.好感[0]"))
        assertEquals("缓慢变化", RpMvu.variable(replay.currentData, "stat_data.角色.好感[1]"))
        assertEquals("""["信","笔"]""", RpMvu.variable(replay.dataAtFloor(-1)!!, "stat_data.角色.物品"))
        assertEquals("3", stat(replay)["count"].toString())
        assertEquals("false", stat(replay)["enabled"].toString())
        assertEquals(replay.currentData, RpMvu.replay(config, history).currentData)
        assertEquals(first.rpMvuUpdates, Json.decodeFromString<UIMessage>(Json.encodeToString(first)).rpMvuUpdates)
    }

    @Test fun selectedVariantsAreReplayedWithoutMixingOldRepliesOrDuplicateIds() {
        val a = reply("""甲<UpdateVariable>_.add('count', 1);</UpdateVariable>""")
        val b = reply("""乙<UpdateVariable>_.add('count', 9);</UpdateVariable>""")
        val user = UIMessage.user("开始")
        assertEquals("2", stat(RpMvu.replay(config, listOf(user, a, a)))["count"].toString())
        assertEquals("10", stat(RpMvu.replay(config, listOf(user, b)))["count"].toString())
        assertEquals("1", stat(RpMvu.replay(config, listOf(user)))["count"].toString())
        assertEquals("2", stat(RpMvu.replay(config, listOf(user, a.copy(id = Uuid.random()))))["count"].toString())
    }

    @Test fun incompleteAndUserAuthoredAndFencedCodeNeverApply() {
        val raw = """<UpdateVariable>_.add('count', 10);</UpdateVariable>"""
        val completed = reply(raw)
        val history = listOf(UIMessage.user(raw), UIMessage.assistant(raw), UIMessage.assistant(raw).copy(isContextCheckpoint = true))
        assertEquals("1", stat(RpMvu.replay(config, history))["count"].toString())
        assertEquals("11", stat(RpMvu.replay(config, history + completed))["count"].toString())
        assertTrue(reply("<UpdateVariable>_.add('count', 20);").rpMvuUpdates.isEmpty())
        val code = "\u0060\u0060\u0060\n" + raw + "\n\u0060\u0060\u0060"
        assertTrue(reply(code).rpMvuUpdates.isEmpty())
        assertTrue(RpMvu.complete(config.copy(enabled = false), UIMessage.assistant(raw)).rpMvuUpdates.isEmpty())
    }

    @Test fun malformedOrReservedOrExpressionRejectsWholeFloorAtomically() {
        val attacks = listOf(
            """_.add('count', 2); _.set('不存在', 3);""",
            """_.add('count', 2); _.set('__proto__.x', 1);""",
            """_.set('count', fetch('https://example.invalid'));""",
            """_.set('count', 2+2);""",
            """<JSONPatch>[{"op":"replace","path":"/count","value":5},{"op":"remove","path":"/missing"}]</JSONPatch>"""
        )
        for (attack in attacks) {
            val m = reply("正文<UpdateVariable>$attack</UpdateVariable>")
            assertEquals(1, m.rpMvuUpdates.size)
            val replay = RpMvu.replay(config, listOf(m))
            assertEquals(attack, "1", stat(replay)["count"].toString())
            assertTrue(replay.warnings.isNotEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) { RpMvu.initialValues("""{"x":1,"x":2}""") }
    }

    @Test fun openingAndDisabledInitWorldRowsApplyOnlyToThisSelectedStory() {
        val world = WorldImporter.parse(Json.parseToJsonElement("""{"entries":[
            {"comment":"[InitVar] 初始值","content":"{\"count\":1}","disable":true}
        ]}""").jsonObject, "卡世界书").book
        assertEquals(1, world.rows.size)
        val local = config.copy(world = world, extensions = RpExtensions(mvu = RpMvuOptions(true)))
        val opening = UIMessage.assistant("开场<UpdateVariable>_.set('count', 2);</UpdateVariable>").copy(isRpOpening = true, isSynthetic = true)
        val snapshot = RpMvu.replay(local, listOf(opening))
        assertEquals("2", stat(snapshot)["count"].toString())
        assertEquals("开场", RpMvu.visibleHistory(local, listOf(opening)).single().toText())
        assertEquals("1", stat(RpMvu.replay(local, emptyList()))["count"].toString())
    }

    @Test fun requestMacrosAndSnapshotUseFullHistoryWithoutContextTruncation() {
        val p = basicRpPreset().let { p ->
            val row = RpEntry("mvu", "读状态", content = "变量 {{get_message_variable::stat_data.角色.好感[0]}}")
            p.copy(entries = listOf(row) + p.entries, orders = listOf(p.orders.single().copy(items =
                listOf(RpOrderItem("mvu", true)) + p.orders.single().items)))
        }
        val m = reply("<UpdateVariable>_.add('角色.好感', 3);</UpdateVariable>")
        val user = UIMessage.user("继续")
        val assembled = RpAssembler.assemble(config.copy(preset = p), listOf(user), mvuHistory = listOf(m, user))
        assertTrue(assembled.messages.any { it.toText() == "变量 13" })
        assertTrue(assembled.messages.any { it.role == MessageRole.SYSTEM && it.toText().contains("【MVU 故事变量】") })
        assertFalse(assembled.messages.any { it.id == m.id })
        val disabled = RpAssembler.assemble(config.copy(extensions = RpExtensions()), listOf(user))
        assertFalse(disabled.messages.any { it.toText().contains("【MVU 故事变量】") })
    }
}
