package com.abobi.video.downloader.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointPolicyTest {
    @Test fun aceitaHttpSoNaRedeLocal() {
        assertEquals("http://192.168.15.22:8099", EndpointPolicy.normalize("192.168.15.22:8099")?.baseUrl)
        assertEquals("http://10.0.0.5:8099", EndpointPolicy.normalize("http://10.0.0.5:8099/")?.baseUrl)
        assertEquals("http://172.16.4.2:8099", EndpointPolicy.normalize("http://172.16.4.2:8099")?.baseUrl)
        assertEquals("http://100.100.1.1:8099", EndpointPolicy.normalize("http://100.100.1.1:8099")?.baseUrl)
        assertEquals("http://127.0.0.1:18099", EndpointPolicy.normalize("http://127.0.0.1:18099")?.baseUrl)
        assertEquals("http://servidor.local:8099", EndpointPolicy.normalize("http://servidor.local:8099")?.baseUrl)
    }

    @Test fun recusaHttpNaInternetParaNaoVazarToken() {
        assertNull(EndpointPolicy.normalize("http://exemplo.com"))
        assertNull(EndpointPolicy.normalize("http://8.8.8.8:8099"))
        assertNull(EndpointPolicy.normalize("http://172.32.0.1:8099"))
        assertNull(EndpointPolicy.normalize("http://192.169.0.1:8099"))
        assertNull(EndpointPolicy.normalize("http://100.128.0.1:8099"))
    }

    @Test fun httpsValeParaQualquerHost() {
        assertEquals("https://caducosilva.tail7c452b.ts.net", EndpointPolicy.normalize("https://caducosilva.tail7c452b.ts.net/")?.baseUrl)
        assertEquals(true, EndpointPolicy.normalize("https://x.exemplo.com:8443")?.secure)
    }

    @Test fun recusaLixo() {
        assertNull(EndpointPolicy.normalize(""))
        assertNull(EndpointPolicy.normalize("ftp://192.168.15.22"))
        assertNull(EndpointPolicy.normalize("http://user:senha@192.168.15.22"))
        assertNull(EndpointPolicy.normalize("http://192.168.15.22:8099/api/x"))
    }
}
