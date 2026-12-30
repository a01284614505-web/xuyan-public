// Offline source wiring checks. Does not emulate Compose or execute Kotlin.
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

const app = 'app/src/main/java/me/rerere/rikkahub/'
const ai = 'ai/src/main/java/me/rerere/ai/'
function check(path, ...markers) {
  const content = readFileSync(path, 'utf8')
  for (const marker of markers) assert.ok(content.includes(marker), path + ' missing ' + marker)
  console.log('OK', path)
}
check(app+'ui/components/message/ChatMessageActions.kt', '引用回复', 'onClick = onQuote')
check(app+'ui/pages/chat/ChatPage.kt', 'ReplyQuote.from(conversation, selected)', 'vm.submitComposer()', 'vm.forkMessage(selected, compact, conversation)')
check(app+'ui/pages/chat/ChatVM.kt', 'draft.quote.resolve(conversation.value, input)', 'sendMessage(_conversationId, parts', 'interruptWith(_conversationId, interruptJob, parts')
check(app+'service/ChatService.kt', 'fork.restoreCompactStory', 'conversationRepo.insertConversationTracked(forkConversation)')
check(app+'ui/pages/assistant/detail/AssistantMemoryPage.kt', 'MemoryTransfer(vm, id', '!assistant.useGlobalMemory')
check(app+'ui/pages/assistant/detail/MemoryTransfer.kt', 'repository.previewImport', 'repository.importNew', 'database.withTransaction', 'openOutputStream')
check(app+'ui/components/message/ChatMessage.kt', 'LocalUriHandler provides workspaceHandler')
check(app+'ui/components/message/WorkspaceUriHandler.kt', 'WorkspaceLink.relative', 'repo.exportMessageFile', 'WorkspaceViewer.open')
check(app+'ui/components/richtext/Markdown.kt', 'MarkdownExtensionsHost', 'MarkdownRpExtensionLeaf')
check(app+'ui/components/richtext/MaterialMarkdown.kt', 'BetterMarkdown(', 'withFootnoteLinks', 'uriHandler.openUri(url)')
check('gradle/libs.versions.toml', 'bettertext = "v0.1.8"')
check(app+'data/ai/ChatRequestFactory.kt', 'collectCompressionReply(turn.model)', 'result.compressionSummaryOrNull()', 'DeferredAttachmentContext.READ_TOOL')
check(ai+'provider/DeferredAttachmentContext.kt', 'projectedPages[key] = extent', 'projectedFiles.add', 'offsetLimitReached')
for (const file of ['claude/ClaudeProvider','google/GoogleProvider','google/InteractionsAPI','openai/ChatCompletionsAPI','openai/ResponseAPI']) {
  check(ai+'provider/providers/'+file+'.kt', 'requestBody.toJsonRequestBody()')
}
