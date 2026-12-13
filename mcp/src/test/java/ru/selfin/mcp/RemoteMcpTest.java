package ru.selfin.mcp;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class RemoteMcpTest {
    @Test
    void limitsAllCallsBySubjectAndResetsWithTheNextMinute() {
        var mcp = new RemoteMcp("http://127.0.0.1", null);
        for (int call = 0; call < 60; call++) assertTrue(mcp.allowCall("one", 10));
        assertFalse(mcp.allowCall("one", 10));
        assertTrue(mcp.allowCall("two", 10));
        assertTrue(mcp.allowCall("one", 11));
    }

    @Test
    void limitsSessionStartsSeparatelyFromToolCalls() {
        var mcp = new RemoteMcp("http://127.0.0.1", null);
        for (int start = 0; start < 12; start++) assertTrue(mcp.allowStart("one", 10));
        assertFalse(mcp.allowStart("one", 10));
        assertTrue(mcp.allowStart("two", 10));
        assertTrue(mcp.allowCall("one", 10));
        assertTrue(mcp.allowStart("one", 11));
    }

    @Test
    void inspectsTheToolNameBeforeStartingTheHttpStream() {
        assertEquals("commit_entries", tool("""
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"commit_entries"}}
                """));
        assertNull(tool("""
                {"jsonrpc":"2.0","id":"form","result":{"action":"accept","content":{"confirm":true}}}
                """));
        assertNull(tool("{"));
    }

    private static String tool(String body) {
        return RemoteMcp.requestedTool(RemoteMcp.readMessage(body.getBytes(StandardCharsets.UTF_8)));
    }
}
