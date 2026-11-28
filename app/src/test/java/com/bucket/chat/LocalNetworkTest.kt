package com.bucket.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkTest {
    @Test fun matchesRnCases() {
        listOf(
            "http://10.113.197.173:8000", "http://192.168.1.5/v1", "http://172.16.0.1", "http://localhost:11434",
            "http://box.local:5000", "http://myserver:8080", "http://[::1]:8000", "http://[fd00::1]/",
            "http://user@192.168.0.2", "http://100.64.0.1",
        ).forEach { assertTrue(it, LocalNetwork.isLocalNetworkUrl(it)) }
        listOf("https://api.openai.com/v1", "http://8.8.8.8", "http://172.32.0.1", "cat's api", "")
            .forEach { assertFalse(it, LocalNetwork.isLocalNetworkUrl(it)) }
    }
}
