#!/usr/bin/env python3
"""No-build smoke audit: fixture shape and source wiring, NOT Kotlin runtime validation."""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/main/java/me/rerere/rikkahub"
fixture = json.loads((ROOT / "app/src/test/resources/rp/minimal-chat-completion.json").read_text())
entries = {entry["identifier"]: entry for entry in fixture["prompts"]}
orders = {str(order["character_id"]): order["order"] for order in fixture["prompt_order"]}
assert len(entries) == len(fixture["prompts"])
assert set(orders) == {"100000", "100001"}
assert entries["main"]["enabled"] is False
assert next(ref for ref in orders["100001"] if ref["identifier"] == "main")["enabled"] is True
assert entries["main"]["name"] == entries["tail"]["name"]
assert all(ref["identifier"] in entries for order in orders.values() for ref in order)
assert entries["chatHistory"]["marker"] is True
assert entries["tail"]["injection_depth"] == 0
assert entries["deep"]["injection_depth"] == 4
assert "{{xbgetvar::fixture.summary}}" in entries["unknown"]["content"]
assert fixture["top_p"] == fixture["top_k"] == 0
assert "<<taskjs>>" in fixture["extensions"]["xiaobai_ext"]["scheduledTasks"][0]["tplRaw"]
print("PASS: self-authored fixture shape (two orders, overridden flags, markers, roles, depths, inert extensions)")


def read(path):
    return (SRC / path).read_text()


factory = read("data/ai/ChatRequestFactory.kt")
assert "RpAssembler.assemble(turn.rp, history).messages" in factory
assert "buildStep(createContext(settings, snapshot), conversation.currentMessages).messages" in factory
assert "return buildStep(turn, messages, processingStatus)" in factory
assert "val (requestMessages, params) = buildStep(turn, messages)" in factory
rp_branch = factory.split("val requestMessages = if (turn.rp.enabled) {", 1)[1].split("} else {", 1)[0]
assert "limitContext(assistant.contextMessageLimit).withContinuationHint()" in rp_branch
assert "listOf(DocumentAsPromptTransformer)" in rp_branch
assert "inputTransformers" not in rp_branch
assert "selectedModel.copy(tools = emptySet())" in factory
assert "tools = if (conversation.config?.rp?.enabled == true) emptyList()" in factory
assert "enableMemory = false" in factory
print("PASS: shared preview/send/compression entry and explicit RP isolation branch are wired in source")

config = read("data/model/ConversationConfig.kt")
assert "val rp: RpConfig = RpConfig()" in config
assert "rp = config.rp" in config
service = read("service/ChatService.kt").split("suspend fun updateConversationRp", 1)[1].split("suspend fun previewConversationRp", 1)[0]
assert "session.updateMetadata(" in service and "latest.bindConfig(settings)" in service
assert "persist = conversationRepo::updateConversationConfig" in service
assert "session.flush()" in service
assert "latest.config?.rp?.preset == null" in read("service/ConversationSession.kt")
assert "conversation.config?.rp?.enabled == true" in read("data/ai/MemoryConsolidator.kt")
assert "it.config?.rp?.enabled != true" in read("data/ai/MemoryConsolidator.kt")
assert read("data/ai/tools/ConversationTools.kt").count(".withoutRp(conversationRepo)") == 2
assert "rpContent = rpContent" in read("ui/pages/chat/ChatList.kt")
assert "onSave = vm::updateConversationRp" in read("ui/pages/chat/ChatPage.kt")
assert "onPreview = vm::previewConversationRp" in read("ui/pages/chat/ChatPage.kt")
print("PASS: conversation storage, snapshot preservation, empty draft persistence, UI callbacks and memory exclusions wired")

importer = read("data/rp/RpImporter.kt")
assert 'orders.any { it.id == "100001" }' in importer
assert "else -> null" in importer
assert "redact(root)" in importer and "credential.matches" in importer
assert "value.filterKeys" in importer and "value.map { redact" in importer
new_sources = list((SRC / "data/rp").glob("*.kt")) + [SRC / "ui/pages/chat/RpEditor.kt"]
for path in new_sources:
    source = path.read_text()
    assert not re.search(r"\bfun\s+(import|class|object|when|is|in)\s*\(", source), path
    assert not re.search(r"\b(eval|Runtime\.getRuntime|ProcessBuilder|WebView)\s*\(", source), path
print("PASS: source guards for order selection, redaction and absence of script execution APIs")
print("LIMIT: Kotlin tests, Android compilation, provider serialization and device UI have NOT been executed.")
