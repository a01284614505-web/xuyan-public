package me.rerere.rikkahub.data.rp

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.random.Random

private const val RUN_LIMIT = 131072
private val worldMacro = Regex("\\{\\{([^{}]+)\\}\\}")

private fun UIMessage.storyParts(warnings: MutableSet<String>): List<String>? {
    if (isContextCheckpoint || (isSynthetic && !isRpOpening) ||
        role != MessageRole.USER && role != MessageRole.ASSISTANT || parts.any { it is UIMessagePart.Tool }
    ) return null
    // Stream providers can deliver a logical text run as any number of adjacent Text parts.
    // Scan the same bounded suffix regardless of fragmentation, never across a non-text or
    // metadata boundary. Traverse from the recent end; earlier chunks cannot enlarge the cap.
    val runs = mutableListOf<String>()
    val chunks = ArrayDeque<String>()
    var charsLeft = RUN_LIMIT
    fun reportShortenedRun() {
        warnings += "世界书扫描或计时回放遇到长文本，每段连续正文只取末尾 $RUN_LIMIT 个 UTF-16 字符，较早的关键词可能未命中"
    }
    fun flush() {
        if (chunks.isNotEmpty() && runs.size < 128) {
            val text = chunks.joinToString("")
            if (text.isNotBlank()) runs += text
        }
        chunks.clear()
        charsLeft = RUN_LIMIT
    }
    for (part in parts.asReversed()) {
        if (part is UIMessagePart.Text && part.metadata == null) {
            if (part.text.length > charsLeft) reportShortenedRun()
            if (charsLeft > 0 && part.text.isNotEmpty()) {
                val tail = part.text.takeLast(charsLeft)
                chunks.addFirst(tail)
                charsLeft -= tail.length
            }
        } else {
            flush()
            if (runs.size >= 128) {
                warnings += "世界书单条对白扫描达到 128 段上限"
                break
            }
            if (part is UIMessagePart.Text) {
                if (part.text.length > RUN_LIMIT) reportShortenedRun()
                val tail = part.text.takeLast(RUN_LIMIT)
                if (tail.isNotBlank()) runs += tail
            }
        }
        if (runs.size >= 128) {
            warnings += "世界书单条对白扫描达到 128 段上限"
            break
        }
    }
    flush()
    return runs.takeIf { it.isNotEmpty() }
}

private data class WorldExpansion(val value: String? = null, val reason: String? = null)

private fun WorldRow.expand(profile: RpProfile, variable: ((String) -> String?)?, limit: Int): WorldExpansion {
    val output = StringBuilder()
    var start = 0
    for (match in worldMacro.findAll(text)) {
        val escaped = match.range.first > start && text[match.range.first - 1] == '\\'
        val literalEnd = if (escaped) match.range.first - 1 else match.range.first
        val value = if (escaped) match.value else when (match.groupValues[1].lowercase()) {
            "char" -> profile.character
            "user" -> profile.user
            else -> variable?.invoke(match.groupValues[1]) ?: return WorldExpansion(
                reason = "不支持的宏 ${match.groupValues[1].substringBefore("::").take(64)}（如需字面量，在 {{ 前加反斜杠）",
            )
        }
        if (literalEnd - start > limit - output.length ||
            value.length > limit - output.length - (literalEnd - start)
        ) return WorldExpansion(reason = "宏展开超过本地资源上限 $limit UTF-16 字符")
        output.append(text, start, literalEnd)
        output.append(value)
        start = match.range.last + 1
    }
    if (text.length - start > limit - output.length) return WorldExpansion(reason = "正文超过本地资源上限 $limit UTF-16 字符")
    output.append(text, start, text.length)
    return WorldExpansion(output.toString())
}

// A local estimate for expanded lore only. The existing final request budget remains authoritative.
private fun String.worldTokens(): Int {
    val ascii = count { it.code < 128 }
    return length - ascii + (ascii + 3) / 4
}

internal fun RpWorld.resolve(
    history: List<UIMessage>,
    profile: RpProfile,
    warnings: MutableSet<String>,
    mvuVariable: ((String) -> String?)? = null,
    story: List<UIMessage> = history,
    maxDepth: Int = history.size,
    worldContextTokens: Int? = null,
    relativeFormat: String? = null,
    onBudget: ((WorldBudgetUsage) -> Unit)? = null,
    context: WorldScanContext = WorldScanContext(profile),
    anchorAvailable: (WorldRow) -> Boolean = { false },
    available: (Boolean) -> Boolean,
): List<Pair<WorldRow, String>> {
    diagnostics.forEach { warnings += "世界书 · $it" }
    if (!enabled) {
        warnings += "世界书 $source 已关闭"
        return emptyList()
    }
    val budget = activationBudget(worldContextTokens)
    if (budget == null) {
        warnings += "世界书预算配置无效或所选模型输入窗口未知；本次未注入，世界书数据保留。请检查模型和预算设置。"
        return emptyList()
    }
    val flexible = budgetMode != WorldBudgetMode.LEGACY
    if (flexible) {
        warnings += "世界书预算：${budget.tokens} 估算 token（模型可用输入窗口 ${budget.modelInputWindow}，不含预留输出）；条目上限 ${maxActiveEntries ?: "未设置"}。"
        warnings += "世界书本地资源保护：单次最多 ${WorldResources.MAX_ACTIVE_CHARS} UTF-16 字符；扫描工作超过上限会停止，不改变保存内容。"
    }
    if (rows.any { it.enabled && it.ignoreBudget })
        warnings += "忽略预算条目可超过世界书 token 配额，仍计入用量并受本地上限和最终请求预算约束"
    if (rows.any { it.enabled && it.filters.isNotEmpty() })
        warnings += "世界书身份筛选按本地角色名、用户名和卡片标签匹配，无法解析酒馆文件名、头像或标签 ID"
    val current = mutableListOf<List<String>>()
    var remaining = 128
    var scanChars = 0
    for (message in history.asReversed()) {
        val parts = message.storyParts(warnings)?.take(remaining) ?: continue
        scanChars += parts.sumOf { it.length }
        if (scanChars > WorldResources.MAX_ACTIVE_CHARS) {
            warnings += "世界书扫描正文超过 4 Mi 字符，本次未注入"
            return emptyList()
        }
        current += parts
        remaining -= parts.size
        if (remaining == 0 || current.size == 64) {
            warnings += "世界书当前扫描窗口已达上限（最多 64 条对白、128 段正文），各条目仍按自身扫描深度匹配"
            break
        }
    }
    val timed = rows.any { it.enabled && (it.sticky > 0 || it.cooldown > 0) }
    // Prefix seeds exclude random message IDs (draft previews can create a new ID).
    val path = ArrayDeque<List<String>>()
    val seeds = ArrayDeque<Int>()
    var seed = 17
    var turn = 0
    val needsPath = timed || rows.any { it.enabled && (it.delay > 0 || it.probability < 100 || it.group.isNotEmpty()) }
    var replaySize = 0
    if (needsPath) for (message in story) {
        val parts = message.storyParts(warnings) ?: continue
        turn++
        seed = 31 * (31 * seed + message.role.ordinal) + parts.hashCode()
        if (timed) {
            replaySize += parts.sumOf { it.length }
            path.addLast(parts)
            seeds.addLast(seed)
            if (path.size > 320) {
                replaySize -= path.removeFirst().sumOf { it.length }
                seeds.removeFirst()
            }
            if (replaySize > 4 * 1024 * 1024) break
        }
    }
    if (replaySize > 4 * 1024 * 1024) {
        warnings += "世界书计时回放文本过长，本次未注入"
        return emptyList()
    }
    val first = if (timed && turn > 0) maxOf(1, turn - 256) else turn
    if (first > 1 && timed) warnings += "世界书计时仅回放最近 256 条对白"
    if (budget.tokens != null) warnings += "世界书 token 预算按展开正文估算，英文每 4 字符、非 ASCII 每 UTF-16 字符计 1；最终请求预算独立校验"
    val stickyEnd = IntArray(rows.size)
    val ready = IntArray(rows.size)
    val expanded = mutableMapOf<Int, WorldExpansion>()
    var cachedChars = 0
    fun expansionFor(i: Int): WorldExpansion {
        expanded[i]?.let { return it }
        val value = rows[i].expand(profile, mvuVariable, if (flexible) WorldResources.MAX_ACTIVE_CHARS else 32000)
        if (!timed) return value
        // Timed replay must reuse one expansion per row. Do not let many macro-expanded
        // entries consume unlimited memory. Fail closed for the excess, with diagnostics.
        val length = value.value?.length ?: 0
        val retained = if (length > WorldResources.MAX_TIMED_EXPANSION_CHARS - cachedChars)
            WorldExpansion(reason = "计时回放展开缓存达到本地资源上限，条目保留但未注入")
        else value.also { cachedChars += length }
        expanded[i] = retained
        return retained
    }
    val reasons = Array(rows.size) { "未命中" }
    // Fresh ST bindings follow descending order regardless of constant status.
    // Retain the existing priority policy for native and persisted books.
    val ordered = when {
        stOrdering -> rows.indices.sortedWith(compareByDescending<Int> { rows[it].priority }
            .thenByDescending { rows[it].insertionOrder })
        flexible -> rows.indices.sortedWith(compareByDescending<Int> { rows[it].constant }
            .thenByDescending { rows[it].priority }.thenByDescending { rows[it].insertionOrder })
        else -> rows.indices.sortedByDescending { rows[it].priority }
    }
    val activeSlots = rows.map {
        if (it.anchor == WorldAnchor.CHARACTER) it.depth != null || available(it.before) else anchorAvailable(it)
    }
    val filters = rows.map(context::accepts)
    val extra = rows.map(context::extra)
    val groups = rows.map { it.group.split(',').map(String::trim).filter(String::isNotEmpty).distinct() }
    val scored = rows.indices.filter { rows[it].groupScoring }.flatMap { groups[it] }.toSet()
    val levels = rows.filter { it.enabled && it.delayUntilRecursion }.map { it.recursionLevel }.distinct().sorted()
    val patterns = mutableMapOf<String, com.google.re2j.Pattern>()
    var regexCompiles = 0
    val initialized = rows.map { RpMvu.isInitRow(it.name) }
    var work = WorldResources.SCAN_WORK
    for (n in first..turn) {
        val index = path.lastIndex - (turn - n)
        val window = if (n == turn) current else path.subList(maxOf(0, index - 63), index + 1).asReversed()
        val prefix = if (n == turn) seed else seeds[index]
        fun roll(key: String, bound: Int) = Random(31 * prefix + key.hashCode()).nextInt(bound)
        val selected = mutableListOf<Pair<WorldRow, String>>()
        val usedGroups = mutableSetOf<String>()
        val done = BooleanArray(rows.size)
        val lore = mutableListOf<String>()
        var chars = budget.characters
        var tokens = budget.tokens ?: Int.MAX_VALUE
        var usedTokens = 0
        var overflow = false
        var searchDepth = scanDepth
        var minimumPass = false
        var recursion = false
        var levelIndex = 0
        var recursionPasses = 0
        val scores = IntArray(rows.size)
        for (step in 1..80) {
            val candidates = mutableListOf<Int>()
            fun reason(i: Int): String? {
                work -= 32
                val row = rows[i]
                if (!row.enabled || initialized[i]) return "已关闭或静态初始化"
                if (!activeSlots[i]) return "对应插槽未启用或不兼容"
                val depthLimit = if (n == turn) maxDepth else n
                if (row.depth != null && row.depth !in 0..depthLimit) return "历史深度不足"
                if (!filters[i]) return "角色、标签或用户身份筛选不符"
                val trigger = if (n == turn) context.trigger else "normal"
                if (row.triggers.isNotEmpty() && trigger !in row.triggers) return "生成类型不符（当前 $trigger）"
                if (groups[i].any { it in usedGroups }) return "同组已选"
                if (n < row.delay) return "延迟"
                if (n < stickyEnd[i]) return null
                if (n < ready[i]) return "冷却"
                if (row.delayUntilRecursion && (!recursion || row.recursionLevel > (levels.getOrNull(levelIndex) ?: 0)))
                    return "等待递归层级 ${row.recursionLevel}"
                if (recursion && row.excludeRecursion) return "排除递归"
                if (row.decorator == "@@dont_activate") return "装饰器禁止激活"
                val forced = row.constant || row.decorator == "@@activate"
                val score = groups[i].any { it in scored }
                if (forced && (!score || row.keys.isEmpty())) return null
                val depth = (row.scanDepth ?: searchDepth).coerceIn(0, 64)
                var invalid = false
                // ST builds one sentinel-separated buffer per entry. Only regex keys
                // need to allocate it. Non-text parts never enter the buffer.
                var regexBuffer: String? = null
                fun hit(raw: String): Boolean {
                    work -= raw.length + 1L
                    if (work < 0 || depth == 0) return false
                    val word = if ("{{" in raw) {
                        val expandedKey = row.copy(text = raw).expand(profile, mvuVariable, WorldResources.MAX_KEY_CHARS)
                        expandedKey.value?.trim() ?: run { invalid = true; return false }
                    } else raw
                    if (word.isBlank()) return false
                    val pattern = if (word.startsWith('/') && word.lastIndexOf('/') > 0) {
                        try {
                            patterns[word] ?: run {
                                if (++regexCompiles > 4096) { work = -1; return false }
                                if (patterns.size >= 256) patterns.clear()
                                worldPattern(word)?.also { patterns[word] = it }
                            }
                        } catch (_: RuntimeException) {
                            invalid = true
                            return false
                        }
                    } else null
                    val dialogue = window.asSequence().take(depth).flatten().take(128)
                    val recursiveText = if (minimumPass) emptySequence() else lore.asSequence()
                    val parts = dialogue + extra[i].asSequence() + recursiveText
                    if (pattern == null) {
                        for (part in parts) {
                            work -= (part.length + 1L) * (1 + word.length / 64)
                            if (work < 0) return false
                            if (row.literalHit(part, word)) return true
                        }
                        return false
                    }
                    val size = regexBuffer?.length ?: parts.sumOf { it.length + 2 }
                    work -= (size + 1L) * (1 + word.length / 8)
                    if (work < 0 || size > WorldResources.MAX_ACTIVE_CHARS) {
                        work = -1
                        return false
                    }
                    val buffer = regexBuffer ?: parts.joinToString("\n\u0001", prefix = "\u0001") { it.trim() }
                        .also { regexBuffer = it }
                    return pattern.matcher(buffer).find()
                }
                val primary = if (score) row.keys.count(::hit) else if (row.keys.any(::hit)) 1 else 0
                if (invalid) return "关键词宏或正则不支持"
                if (!forced && primary == 0) return "最近 $depth 条对白及扫描来源未命中"
                val secondary = row.secondaryKeys.count(::hit)
                if (invalid) return "次关键词宏或正则不支持"
                val all = secondary == row.secondaryKeys.size
                scores[i] = primary + if (primary > 0 && (row.selectiveLogic == 0 ||
                    row.selectiveLogic == 3 && all)) secondary else 0
                if (forced || row.secondaryKeys.isEmpty()) return null
                val matched = when (row.selectiveLogic) {
                    0 -> secondary > 0
                    1 -> !all
                    2 -> secondary == 0
                    3 -> all
                    else -> false
                }
                return if (matched) null else "次关键词条件不符"
            }
            for (i in ordered) {
                if (done[i]) continue
                val skip = reason(i)
                if (work < 0) {
                    warnings += "世界书扫描超过本地资源保护上限（约 1.5 亿字符比较），本次未注入；可降低扫描深度，保存的条目未改变"
                    return emptyList()
                }
                if (skip != null) reasons[i] = skip else {
                    done[i] = true
                    candidates += i
                }
            }
            val losers = mutableSetOf<Int>()
            val inclusion = linkedMapOf<String, MutableList<Int>>()
            for (i in candidates) for (group in groups[i]) inclusion.getOrPut(group) { mutableListOf() }.add(i)
            for ((group, all) in inclusion) {
                val remainingMembers = all.filterNot { it in losers }
                if (remainingMembers.size <= 1) continue
                val best = remainingMembers.maxOf { scores[it] }
                val members = remainingMembers.filter {
                    !rows[it].groupScoring || scores[it] == best || n < stickyEnd[it]
                }
                losers.addAll(remainingMembers.filter { rows[it].groupScoring && scores[it] < best && n >= stickyEnd[it] })
                val winner = members.firstOrNull { n < stickyEnd[it] }
                    ?: members.filter { rows[it].groupOverride }.maxByOrNull { rows[it].insertionOrder }
                    ?: run {
                        fun weight(i: Int) = rows[i].groupWeight.coerceIn(1, 10000)
                        var ticket = roll("group/$group", members.sumOf { weight(it) })
                        members.first { ticket -= weight(it); ticket < 0 }
                    }
                losers.addAll(members.filter { it != winner })
            }
            val previous = lore.size
            for (i in candidates.sortedByDescending { n < stickyEnd[it] }) {
                val row = rows[i]
                val sticky = n < stickyEnd[i]
                if (i in losers) {
                    done[i] = false // winner can still fail probability
                    reasons[i] = "分组未选中（得分 ${scores[i]}）"
                    continue
                }
                if (!sticky && row.probability < 100 && roll("row/$i/${row.name}", 100) >= row.probability) {
                    reasons[i] = "概率未通过"
                    continue
                }
                if (flexible && overflow && !row.ignoreBudget) {
                    reasons[i] = "预算溢出后停止激活"
                    continue
                }
                val expansion = expansionFor(i)
                val text = expansion.value
                // The flexible budget includes wi_format text actually inserted by a relative
                // world slot. Recursion still uses the original expanded lore, not its wrapper.
                val output = if (text != null && flexible && row.anchor == WorldAnchor.CHARACTER && row.depth == null && relativeFormat != null)
                    relativeFormat.replace("{0}", text) else text
                val cost = output?.worldTokens() ?: 0
                when {
                    text.isNullOrBlank() || output == null -> {
                        reasons[i] = expansion.reason ?: "展开后正文为空"
                        if (flexible && expansion.reason?.contains("资源上限") == true) overflow = true
                    }
                    selected.size >= budget.entries -> {
                        reasons[i] = "条目预算不足（已用 ${selected.size} / ${budget.entries}）"
                        overflow = true
                    }
                    output.length > chars -> {
                        reasons[i] = "字符预算不足（展开后 ${output.length}，剩余 $chars；UTF-16）"
                        overflow = true
                    }
                    !row.ignoreBudget && cost > tokens -> {
                        reasons[i] = "token 预算不足（展开后估算 $cost，剩余 $tokens）"
                        overflow = true
                    }
                    else -> {
                        chars -= output.length
                        if (budget.tokens != null) tokens = (tokens - cost).coerceAtLeast(0)
                        usedTokens += cost
                        selected += row to text
                        if (!row.preventRecursion) lore += text
                        usedGroups.addAll(groups[i])
                        reasons[i] = ""
                        if (!sticky) {
                            stickyEnd[i] = n + maxOf(1, row.sticky)
                            ready[i] = stickyEnd[i] + row.cooldown
                        }
                    }
                }
            }
            if (flexible && overflow) break
            val recurse = maxSteps > 1 && (lore.size > previous || minimumPass && lore.isNotEmpty())
            minimumPass = false
            recursion = false
            if (recurse && recursionPasses < maxSteps.coerceAtMost(8) - 1) {
                recursion = true
                recursionPasses++
            } else if (selected.size < minActivations && searchDepth <= window.size && searchDepth < 64 &&
                (minActivationsDepthMax == 0 || searchDepth <= minActivationsDepthMax)) {
                minimumPass = true
                searchDepth++
            } else if (maxSteps > 1 && levelIndex < levels.lastIndex && recursionPasses < maxSteps.coerceAtMost(8) - 1) {
                levelIndex++
                recursion = true
                recursionPasses++
            } else {
                if (n == turn && recurse && done.any { !it }) warnings += "世界书已达递归扫描上限，未继续递归"
                break
            }
        }
        if (n == turn) {
            if (selected.size < minActivations) warnings += "世界书未达到最低激活数 $minActivations"
            val skipped = reasons.indices.filter { reasons[it].isNotEmpty() }
            skipped.take(WorldResources.MAX_PREVIEW_DIAGNOSTICS).forEach { i ->
                warnings += "世界书 ${rows[i].name} · ${reasons[i]}"
            }
            if (skipped.size > WorldResources.MAX_PREVIEW_DIAGNOSTICS)
                warnings += "其余 ${skipped.size - WorldResources.MAX_PREVIEW_DIAGNOSTICS} 条未在预览逐条列出；保存内容不变"
            if (overflow) warnings += "世界书预算溢出：已激活 ${selected.size} 条、估算 $usedTokens token；超预算条目未发送，保存内容不变"
            if (flexible) warnings += "世界书本次激活 ${selected.size} / ${rows.size} 条，估算 $usedTokens / ${budget.tokens} token，UTF-16 ${budget.characters - chars} 字符"
            onBudget?.invoke(WorldBudgetUsage(budgetMode, budget, selected.size, budget.characters - chars, usedTokens, overflow))
            // ST sorts descending and prepends, reversing ties within an anchor.
            return if (stOrdering) selected.sortedByDescending { it.first.insertionOrder }.asReversed()
            else selected.sortedBy { it.first.insertionOrder }
        }
    }
    return emptyList()
}
