package dev.stevanmosquetti.openplaud.service

import dev.stevanmosquetti.openplaud.client.EjabberdClient
import dev.stevanmosquetti.openplaud.dto.GroupResponse
import dev.stevanmosquetti.openplaud.dto.OperatorResponse
import dev.stevanmosquetti.openplaud.entity.Group
import dev.stevanmosquetti.openplaud.entity.Operator
import dev.stevanmosquetti.openplaud.repository.OperatorGroupRepository
import dev.stevanmosquetti.openplaud.repository.OperatorRepository
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.web.server.ResponseStatusException
import java.util.Optional
import java.util.UUID

class OperatorServiceTest {

    private val operatorRepository = Mockito.mock(OperatorRepository::class.java)
    private val operatorGroupRepository = Mockito.mock(OperatorGroupRepository::class.java)
    private val ejabberd = Mockito.mock(EjabberdClient::class.java)
    private lateinit var service: OperatorService
    private val operatorId = UUID.randomUUID()
    private val groupId = UUID.randomUUID()
    private val group = Group(name = "Support Team", node = "supportteam", service = "conference", id = groupId)

    @BeforeEach
    fun setUp() {
        service = OperatorService(operatorRepository, operatorGroupRepository, ejabberd)
    }

    @Test
    fun registersXmppUserBeforePersistingOperator() {
        Mockito.`when`(operatorRepository.findAll()).thenReturn(emptyList())
        val saved = Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")
        Mockito.`when`(operatorRepository.save(Mockito.any(Operator::class.java))).thenReturn(saved)

        val response = runBlocking { service.register("John Doe", "johndoe@email.com", "pw123") }

        val inOrder = Mockito.inOrder(ejabberd, operatorRepository, operatorGroupRepository)
        runBlocking { inOrder.verify(ejabberd).registerUser("johndoe", "pw123") }
        inOrder.verify(operatorRepository).save(Mockito.any(Operator::class.java))
        assertEquals(saved.id, response.id)
        assertEquals("John Doe", response.name)
        assertEquals("johndoe@email.com", response.email)
        assertEquals("johndoe", response.xmppUser)
        assertEquals("pw123", response.initialPassword)
    }

    @Test
    fun generatesPasswordWhenOmitted() {
        Mockito.`when`(operatorRepository.findAll()).thenReturn(emptyList())
        val saved = Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")
        Mockito.`when`(operatorRepository.save(Mockito.any(Operator::class.java))).thenReturn(saved)

        val response = runBlocking { service.register("John Doe", "johndoe@email.com", null) }

        val generated = checkNotNull(response.initialPassword)
        runBlocking { Mockito.verify(ejabberd).registerUser("johndoe", generated) }
        assertEquals(24, generated.length)
    }

    @Test
    fun rejectsOperatorWithTakenXmppUser() {
        Mockito.`when`(operatorRepository.findAll()).thenReturn(listOf(
            Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")))

        assertFailsWith<ConflictException> { runBlocking { service.register("john doe", "johndoe@email.com", "pw") } }

        Mockito.verify(operatorRepository, Mockito.never()).save(Mockito.any(Operator::class.java))
    }

    @Test
    fun rejectsNameWithoutValidLocalpart() {
        assertFailsWith<InvalidSlugException> { runBlocking { service.register("a", "email", "pw") } }
        assertFailsWith<InvalidSlugException> { runBlocking { service.register("!!?", "email", "pw") } }
    }

    @Test
    fun unregistersXmppUserWhenPersistenceFails() {
        Mockito.`when`(operatorRepository.findAll()).thenReturn(emptyList())
        val dbError = RuntimeException("database down")
        Mockito.`when`(operatorRepository.save(Mockito.any(Operator::class.java))).thenThrow(dbError)

        val error = assertFailsWith<RuntimeException> { runBlocking { service.register("John Doe", "johndoe@email.com", "pw") } }

        // The exception crosses a withContext(Dispatchers.IO) boundary, which returns a
        // copy of the exception (original kept as cause); assert on the message instead.
        assertEquals("database down", error.message)
        val inOrder = Mockito.inOrder(ejabberd)
        runBlocking {
            inOrder.verify(ejabberd).registerUser("johndoe", "pw")
            inOrder.verify(ejabberd).unregisterUser("johndoe")
        }
    }

    @Test
    fun removeOperatorDeletesRowsThenUnregistersXmppUser() {
        val saved = Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")
        Mockito.`when`(operatorRepository.findById(saved.id)).thenReturn(Optional.of(saved))

        runBlocking { service.removeOperator(saved.id) }

        val inOrder = Mockito.inOrder(operatorGroupRepository, operatorRepository, ejabberd)
        inOrder.verify(operatorGroupRepository).deleteByOperator(saved.id)
        inOrder.verify(operatorRepository).deleteById(saved.id)
        runBlocking { inOrder.verify(ejabberd).unregisterUser("johndoe") }
    }

    @Test
    fun removeOperatorRejectsUnknownOperator() {
        val operatorId = UUID.randomUUID()
        Mockito.`when`(operatorRepository.findById(operatorId)).thenReturn(Optional.empty())

        assertFailsWith<NotFoundException> { runBlocking { service.removeOperator(operatorId) } }

        Mockito.verifyNoInteractions(operatorGroupRepository)
    }

    @Test
    fun removeOperatorDeletesRowsBeforeUnregisterFailure() {
        val saved = Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")
        Mockito.`when`(operatorRepository.findById(saved.id)).thenReturn(Optional.of(saved))
        runBlocking { Mockito.`doThrow`(RuntimeException("xmpp down")).`when`(ejabberd).unregisterUser("johndoe") }

        assertFailsWith<RuntimeException> { runBlocking { service.removeOperator(saved.id) } }

        Mockito.verify(operatorGroupRepository).deleteByOperator(saved.id)
        Mockito.verify(operatorRepository).deleteById(saved.id)
    }

    @Test
    fun registerPropagatesDatabaseErrorWhenCompensationUnregisterFails() {
        Mockito.`when`(operatorRepository.findAll()).thenReturn(emptyList())
        val dbError = RuntimeException("database down")
        Mockito.`when`(operatorRepository.save(Mockito.any(Operator::class.java))).thenThrow(dbError)
        runBlocking { Mockito.`doThrow`(RuntimeException("xmpp down")).`when`(ejabberd).unregisterUser("johndoe") }

        val error = assertFailsWith<RuntimeException> { runBlocking { service.register("John Doe", "johndoe@email.com", "pw") } }

        // The exception crosses a withContext(Dispatchers.IO) boundary, which returns a
        // copy of the exception (original kept as cause); assert on the message instead.
        assertEquals("database down", error.message)
    }

    @Test
    fun checkAccessForwardsToEjabberdWhenOperatorExists() {
        Mockito.`when`(ejabberd.extractCredentialsFromHeader()).thenReturn(mapOf("user" to "johndoe", "password" to "pw"))
        Mockito.`when`(operatorRepository.existsByOperatorUsername("johndoe")).thenReturn(true)

        runBlocking { service.checkAccess() }

        runBlocking { Mockito.verify(ejabberd).checkOperatorAccess() }
    }

    @Test
    fun checkAccessRejectsUnknownOperator() {
        Mockito.`when`(ejabberd.extractCredentialsFromHeader()).thenReturn(mapOf("user" to "unknown", "password" to "pw"))
        Mockito.`when`(operatorRepository.existsByOperatorUsername("unknown")).thenReturn(false)

        assertFailsWith<ResponseStatusException> { runBlocking { service.checkAccess() } }

        runBlocking { Mockito.verify(ejabberd, Mockito.never()).checkOperatorAccess() }
    }

    @Test
    fun checkAccessRejectsMissingCredentials() {
        Mockito.`when`(ejabberd.extractCredentialsFromHeader()).thenReturn(mapOf("password" to "pw"))

        assertFailsWith<ResponseStatusException> { runBlocking { service.checkAccess() } }
    }

    @Test
    fun changePasswordForwardsToEjabberd() {
        runBlocking { service.changePassword("johndoe", "oldpass", "newpass") }

        runBlocking { Mockito.verify(ejabberd).changePassword("johndoe", "oldpass", "newpass") }
    }

    @Test
    fun getListOfOperatorsMapsEntities() {
        val saved = Operator(name = "John Doe", email = "johndoe@email.com", username = "johndoe")
        Mockito.`when`(operatorRepository.findAll()).thenReturn(listOf(saved))

        val response = runBlocking { service.getListOfOperators() }

        runBlocking { Mockito.verify(ejabberd).checkOperatorAccess() }
        assertEquals(listOf(OperatorResponse(saved.id, "John Doe", "johndoe@email.com", "johndoe")), response)
    }

    @Test
    fun getListOfGroupsForTheOperatorMapsEntities() {
        Mockito.`when`(operatorGroupRepository.listGroupsByOperatorId(operatorId)).thenReturn(listOf(group))

        val response = runBlocking { service.getListOfGroupsForTheOperator(operatorId) }

        runBlocking { Mockito.verify(ejabberd).checkOperatorAccess() }
        assertEquals(listOf(GroupResponse(group.id, "Support Team", "supportteam", "conference")), response)
    }
}
