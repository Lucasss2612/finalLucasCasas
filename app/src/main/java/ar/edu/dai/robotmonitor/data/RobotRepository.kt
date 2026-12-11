package ar.edu.dai.robotmonitor.data

import android.content.Context
import androidx.room.withTransaction
import ar.edu.dai.robotmonitor.domain.OperatorInfo
import ar.edu.dai.robotmonitor.domain.Robot
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.local.RobotEntity
import ar.edu.dai.robotmonitor.local.SyncInfo
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.OperationReply
import ar.edu.dai.robotmonitor.remote.RobotDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Única puerta de acceso a datos. Room es la fuente de verdad de la flota:
 * la UI observa Room y la red solo la reemplaza cuando una consulta es exitosa.
 */
class RobotRepository(
    private val database: RobotDatabase,
    private val client: ApiClient
) {
    private val dao = database.robotDao()

    /** Flota guardada, observable (se actualiza sola al reemplazarse). */
    val robots: Flow<List<Robot>> = dao.observarTodos().map { list -> list.map { it.toDomain() } }

    /** Momento de la última consulta exitosa; null si nunca hubo una. */
    val lastSuccessAt: Flow<Long?> = dao.observarUltimaSync()

    /**
     * GET /robots. Si falla (HTTP, timeout, configuración inválida) lanza la excepción
     * ANTES de tocar la base: la última información válida se conserva.
     * Si tiene éxito, reemplaza la flota completa en una sola transacción
     * (una lista vacía válida deja la flota vacía).
     */
    suspend fun actualizarFlota() {
        val dtos = client.api.obtenerRobots()
        val entities = dtos.map { it.toEntity() }
        val now = System.currentTimeMillis()
        database.withTransaction {
            dao.eliminarTodos()
            dao.insertarTodos(entities)
            dao.guardarSync(SyncInfo(lastSuccessAt = now))
        }
    }

    /** POST /robots/{id}/operations. Lanza excepción si no hay respuesta. */
    suspend fun solicitarOperacion(id: String): OperationReply = client.api.solicitarOperacion(id)

    /** Consulta auxiliar del directorio de operadores (HTTPS público o mock, según el JSON). */
    suspend fun consultarOperador(): OperatorInfo {
        val publico = client.operatorSource() == OperatorSource.PUBLIC
        val api = if (publico) client.publicOperator else client.mockOperator
        val ficha = api.consultarOperador()
        return OperatorInfo(if (publico) "HTTPS público" else "Mock local", ficha.name, ficha.username)
    }

    companion object {
        @Volatile private var instance: RobotRepository? = null

        /** Inyección de dependencias manual: una sola instancia por proceso. */
        fun get(context: Context): RobotRepository = instance ?: synchronized(this) {
            instance ?: RobotRepository(
                RobotDatabase.get(context),
                ApiClient(MockSettings(context.applicationContext))
            ).also { instance = it }
        }
    }
}

private fun RobotDto.toEntity() = RobotEntity(id, name, sector, battery, status, updatedAt)
private fun RobotEntity.toDomain() = Robot(id, name, sector, battery, status, updatedAt)
