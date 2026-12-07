package dev.stevanmosquetti.openplaud.service

import dev.stevanmosquetti.openplaud.client.EjabberdClient
import dev.stevanmosquetti.openplaud.dto.CreateTempRoomResponse
import dev.stevanmosquetti.openplaud.entity.Operator
import dev.stevanmosquetti.openplaud.repository.OperatorGroupRepository
import dev.stevanmosquetti.openplaud.repository.OperatorRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Manages temp rooms: creates a per-conversation MUC room and controls which group
 * operators keep access.
 */
@Service
class TempRoomService(
    private val operatorGroupRepository: OperatorGroupRepository,
    private val operatorRepository: OperatorRepository,
    private val ejabberd: EjabberdClient,
    @Value("\${ejabberd.muc-service}") var mucService: String,
) {

    private val log = LoggerFactory.getLogger(TempRoomService::class.java)

    /**
     * Creates a temp MUC room for `user` (affiliation `member`) and makes every
     * operator of the group an admin of the room so they can transfer the call.
     * The per-operator room operations fan out concurrently.
     */
    suspend fun create(user: UUID, name: String, groupId: UUID, service: String?): CreateTempRoomResponse {
        val room = "${user}_${groupId}"
        ejabberd.createRoom(room, name, service?: mucService)
        ejabberd.setRoomAffiliation(
            room,
            service?: mucService,
            user.toString(),
            "member")
        val operators: List<Operator> = withContext(Dispatchers.IO) {
            operatorGroupRepository.listOperatorsByGroupId(groupId)
        }
        coroutineScope {
            operators.map { op ->
                async {
                    setAffiliationAndSubscription(room, op.id, "admin", service?: mucService)
                }
            }.awaitAll()
        }

        log.info("Created temporary MUC room '$room' for user '$user' in service '${service?: mucService}'")
        return CreateTempRoomResponse(room, service?: mucService)
    }

    /**
     * Sets the affiliation of a temp MUC room for `user` (affiliation `admin`) and
     * subscribe the operator to the room so they can receive messages.
     */
    private suspend fun setAffiliationAndSubscription(room: String, operatorId: UUID, affiliation: String, service: String?) {
        val operator: Operator = withContext(Dispatchers.IO) {
            operatorRepository.findById(operatorId).get()
        }
        ejabberd.setRoomAffiliation(
            room,
            service?: mucService,
            operator.username,
            affiliation)
        ejabberd.setRoomSubscription(
            room,
            service?: mucService,
            operator.username,
            operator.name)
        log.info("Set room affiliation and subscription for user '${operator.username}' in MUC room '$room' service '${service?: mucService}'")
    }

    /**
     * Sets every operator of the group other than the joining one to `outcast`, so
     * only the joining operator keeps access to the room. The per-operator operations
     * fan out concurrently.
     */
    suspend fun removeAllOtherOperators(operatorId: UUID, groupId: UUID, room: String, service: String?) {
        ejabberd.checkOperatorAccess()
        val operators: List<Operator> = withContext(Dispatchers.IO) {
            operatorGroupRepository.listOperatorsByGroupId(groupId)
        }
        val otherOperators = operators.filter { op -> op.id != operatorId }
        coroutineScope {
            otherOperators.map { op ->
                async {
                    val username = withContext(Dispatchers.IO) { operatorRepository.getUsernameById(op.id) }
                    ejabberd.setRoomAffiliation(room, service?: mucService, username, "outcast")
                }
            }.awaitAll()
        }
        log.info("Operator $operatorId joined room '$room'; outcast ${otherOperators.size} other operator(s) of group $groupId")
    }

    suspend fun transferToAnotherOperator(room: String, operatorId: UUID, previousOperatorId: UUID, service: String?) {
        ejabberd.checkOperatorAccess()
        setAffiliationAndSubscription(room, operatorId, "admin", service?: mucService)
        val previousUsername = withContext(Dispatchers.IO) {
            operatorRepository.getUsernameById(previousOperatorId)
        }
        ejabberd.setRoomAffiliation(
            room,
            service?: mucService,
            previousUsername,
            "outcast")
    }

    /**
     * Destroys the temp MUC room on ejabberd.
     */
    suspend fun removeRoom(room: String, service: String?) {
        ejabberd.destroyRoom(room, service?: mucService)
        log.info("Destroyed temporary MUC room '$room' in service '${service?: mucService}'")
    }

}
