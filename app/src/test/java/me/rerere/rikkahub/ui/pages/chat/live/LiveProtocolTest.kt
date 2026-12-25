package me.rerere.rikkahub.ui.pages.chat.live

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class LiveProtocolTest {
    @Test fun endpointAndTokenDoNotAllowDirectOfficialKeyOrCleartext() {
        assertEquals("wss://relay.example.com/v1/live/sessions", LiveProtocol.relayEndpoint("wss://relay.example.com/v1/live/sessions"))
        for (url in listOf("ws://relay.example.com/v1/live/sessions", "wss://api.openai.com/v1/live/sessions",
            "wss://user@relay.example.com/v1/live/sessions", "wss://relay.example.com/v1/live/sessions?token=abc",
            "wss://relay.example.com/unexpected")) {
            assertTrue(runCatching { LiveProtocol.relayEndpoint(url) }.isFailure)
        }
        assertTrue(runCatching { LiveProtocol.relayToken("sk-not-an-actual-real-secret") }.isFailure)
        assertTrue(runCatching { LiveProtocol.relayToken("foo\nbar".repeat(4)) }.isFailure)
    }

    @Test fun startUsesNativeLiveModelClientDelegationAndPcm() {
        val start = LiveProtocol.json.parseToJsonElement(LiveProtocol.start()).jsonObject
        val session = start.getValue("session").jsonObject
        assertEquals("session.start", start.getValue("type").jsonPrimitive.content)
        assertEquals("gpt-live-1.2", session.getValue("model").jsonPrimitive.content)
        assertEquals("client", session.getValue("delegation").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("24000", session.getValue("audio").jsonObject.getValue("format").jsonObject.getValue("rate").jsonPrimitive.content)
        assertFalse(start.toString().contains("chat.completions"))
        assertFalse(start.toString().contains("messages"))
    }
    @Test fun rawAudioRoundTripAndBounds() {
        val pcm = ByteArray(1920) { it.toByte() }
        val append = LiveProtocol.json.parseToJsonElement(LiveProtocol.appendAudio(pcm)).jsonObject
        assertEquals("session.input_audio.append", append.getValue("type").jsonPrimitive.content)
        val decoded = LiveProtocol.parse("""{"type":"session.output_audio.delta","delta":${append.getValue("audio")}}""") as LiveEvent.Audio
        assertArrayEquals(pcm, decoded.pcm)
        assertTrue(runCatching { LiveProtocol.appendAudio(ByteArray(1921)) }.isFailure)
        assertTrue(runCatching { LiveProtocol.parse("""{"type":"session.output_audio.delta","delta":"AA=="}""") }.isFailure)
    }
    @Test fun captionsAreDeltaNotFakeCompletedChatMessages() {
        val event = LiveProtocol.parse("""{"type":"session.input_transcript.delta","delta":"你好，"}""")
        assertEquals(LiveEvent.Transcript(true, "你好，"), event)
        assertEquals(LiveEvent.Transcript(false, "在吗"), LiveProtocol.parse("""{"type":"session.output_transcript.delta","delta":"在吗"}"""))
        assertEquals(LiveEvent.Other, LiveProtocol.parse("""{"type":"response.output_audio.delta","delta":"AA=="}"""))
    }
    @Test fun startupRejectsWrongApiAndUnapprovedBackendDelegation() {
        assertEquals(LiveEvent.Started, LiveProtocol.parse("""{"type":"session.started","session":{"model":"gpt-live-1.2","delegation":{"type":"client"},"audio":{"format":{"type":"audio/pcm","rate":24000},"output":{"voice":"marin"}}}}"""))
        assertTrue(runCatching { LiveProtocol.parse("""{"type":"session.started","session":{"model":"gpt-realtime"}}""") }.isFailure)
        assertTrue(runCatching { LiveProtocol.parse("""{"type":"session.started","session":{"model":"gpt-live-1.2","delegation":{"type":"client"},"audio":{"format":{"type":"audio/pcm","rate":16000},"output":{"voice":"marin"}}}}""") }.isFailure)
        assertTrue(runCatching { LiveProtocol.parse("""{"type":"session.started","session":{"model":"gpt-live-1.2","delegation":{"type":"responses"}}}""") }.isFailure)
        assertTrue(runCatching { LiveProtocol.parse("""{"type":"session.delegation.created","delegation":{"target":"responses","id":"x"}}""") }.isFailure)
    }
    @Test fun nativeMuteHangupAndFinalUsage() {
        assertTrue(LiveProtocol.mute(true).contains("session.input_audio.mute"))
        assertTrue(LiveProtocol.mute(false).contains("session.input_audio.unmute"))
        assertTrue(LiveProtocol.close().contains("session.close"))
        assertEquals(LiveEvent.Closed(12.5), LiveProtocol.parse("""{"type":"session.closed","usage":{"seconds":12.5}}"""))
        assertEquals(LiveEvent.Error, LiveProtocol.parse("""{"type":"error","message":"not displayed"}"""))
        assertEquals(LiveEvent.Delegation("xyz"), LiveProtocol.parse("""{"type":"session.delegation.created","delegation":{"target":"client","id":"xyz"}}"""))
        assertTrue(LiveProtocol.unsupportedDelegation("xyz").contains("session.commentary.append"))
    }
}
