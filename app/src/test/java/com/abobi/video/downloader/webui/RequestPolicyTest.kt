package com.abobi.video.downloader.webui

import com.abobi.video.downloader.sync.RemoteStatus
import com.abobi.video.downloader.sync.RemoteSubmit
import com.abobi.video.downloader.webui.RequestPolicy.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestPolicyTest {
    @Test fun servidorAceitaEGuardaOPedido() =
        assertEquals(Step.Server("j1"), RequestPolicy.afterSubmit(RemoteSubmit.Accepted("j1")))

    @Test fun recusaOuBaixadorForaVaiParaOCelular() {
        assertEquals(Step.Phone, RequestPolicy.afterSubmit(RemoteSubmit.Refused("site")))
        assertEquals(Step.Phone, RequestPolicy.afterSubmit(RemoteSubmit.Unavailable))
    }

    @Test fun falhaPorLoginVaiParaOCelular() =
        assertEquals(Step.Phone, RequestPolicy.afterStatus("j", RemoteStatus.Failed("login"), 0))

    @Test fun andamentoEQuedaMantemOPedido() {
        assertEquals(Step.Server("j"), RequestPolicy.afterStatus("j", RemoteStatus.Running(false), 0))
        assertEquals(Step.Server("j"), RequestPolicy.afterStatus("j", RemoteStatus.Unavailable, 0))
    }

    @Test fun servidorReiniciadoRepedeEDepoisDesiste() {
        assertEquals(Step.Server(null), RequestPolicy.afterStatus("j", RemoteStatus.Missing, 1))
        assertEquals(Step.Phone, RequestPolicy.afterStatus("j", RemoteStatus.Missing, 2))
    }

    @Test fun carenciaSoParaPedidoQueJaEstavaNoServidor() {
        assertTrue(RequestPolicy.phoneTakesOver(null, 0))
        assertFalse(RequestPolicy.phoneTakesOver("j", 119_999))
        assertTrue(RequestPolicy.phoneTakesOver("j", 120_000))
    }

    @Test fun spotifyEPerfilFicamNoCelular() {
        assertFalse(RequestPolicy.serverCan("https://open.spotify.com/track/1"))
        assertFalse(RequestPolicy.serverCan("ig-media:1"))
        assertTrue(RequestPolicy.serverCan("https://youtu.be/x"))
    }

    @Test fun esperaCresceComTeto() {
        assertEquals(30_000L, RequestPolicy.retryDelayMs(1))
        assertEquals(60_000L, RequestPolicy.retryDelayMs(2))
        assertEquals(240_000L, RequestPolicy.retryDelayMs(4))
        // Nunca sai da fila sozinho: fica guardado e volta mais tarde.
        assertEquals(RequestPolicy.PARKED_RETRY_MS, RequestPolicy.retryDelayMs(5))
        assertEquals(RequestPolicy.PARKED_RETRY_MS, RequestPolicy.retryDelayMs(50))
    }
}
