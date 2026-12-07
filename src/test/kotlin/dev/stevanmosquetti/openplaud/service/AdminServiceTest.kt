package dev.stevanmosquetti.openplaud.service

import dev.stevanmosquetti.openplaud.client.EjabberdClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class AdminServiceTest {

    private val ejabberd = Mockito.mock(EjabberdClient::class.java)
    private val service = AdminService(ejabberd)

    @Test
    fun checkAdminAccessDelegatesToEjabberd() {
        runBlocking { service.checkAdminAccess() }

        runBlocking { Mockito.verify(ejabberd).checkAdminAccess() }
    }
}
