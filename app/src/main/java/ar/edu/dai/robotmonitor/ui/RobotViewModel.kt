package ar.edu.dai.robotmonitor.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.domain.FleetRules
import ar.edu.dai.robotmonitor.domain.OperatorInfo
import ar.edu.dai.robotmonitor.domain.Robot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException

enum class FleetFilter { ALL, CRITICAL }

/** Estado de la flota, distinguiendo los cuatro casos que pide la consigna. */
enum class FleetState { INITIAL_LOADING, EMPTY_CONFIRMED, ERROR_NO_DATA, CONTENT }

sealed interface OperationState {
    object InFlight : OperationState
    data class Accepted(val detail: String) : OperationState
    data class Rejected(val detail: String) : OperationState
    data class Unknown(val detail: String) : OperationState
    data class Blocked(val reason: String) : OperationState
}

sealed interface OperatorState {
    object Idle : OperatorState
    object Loading : OperatorState
    data class Loaded(val info: OperatorInfo) : OperatorState
    data class Failed(val message: String) : OperatorState
}

data class RobotItem(
    val robot: Robot,
    val critical: Boolean,
    val ageSeconds: Long,
    val blockReason: String?,
    val operation: OperationState?
) {
    val canRequest: Boolean get() = blockReason == null
}

data class RobotUiState(
    val fleetState: FleetState = FleetState.INITIAL_LOADING,
    val items: List<RobotItem> = emptyList(),   // ya filtrados y buscados
    val totalRobots: Int = 0,
    val filter: FleetFilter = FleetFilter.ALL,
    val query: String = "",
    val refreshing: Boolean = false,
    val refreshError: String? = null,           // error de la última consulta, si la hubo
    val lastSuccessAt: Long? = null,
    val operator: OperatorState = OperatorState.Idle
)

private data class RefreshStatus(val running: Boolean = false, val error: String? = null)
private data class Stored(val robots: List<Robot>?, val lastSuccessAt: Long?)

class RobotViewModel(
    application: Application,
    private val saved: SavedStateHandle
) : AndroidViewModel(application) {

    private val repository = RobotRepository.get(application)

    // Filtro y búsqueda en SavedStateHandle: sobreviven a la rotación y a la muerte del proceso.
    private val filter: StateFlow<FleetFilter> = saved.getStateFlow(KEY_FILTER, FleetFilter.ALL)
    private val query: StateFlow<String> = saved.getStateFlow(KEY_QUERY, "")

    private val refreshStatus = MutableStateFlow(RefreshStatus())
    private val operations = MutableStateFlow<Map<String, OperationState>>(emptyMap())
    private val operator = MutableStateFlow<OperatorState>(OperatorState.Idle)

    /** Última flota leída de Room (null mientras todavía no se leyó). */
    private val stored: StateFlow<Stored> =
        combine(repository.robots, repository.lastSuccessAt) { r, s -> Stored(r, s) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, Stored(null, null))

    /** Reloj de 1 s para recalcular la antigüedad de la telemetría y las habilitaciones. */
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(1_000)
        }
    }

    val uiState: StateFlow<RobotUiState> = combine(
        stored,
        combine(filter, query) { f, q -> f to q },
        refreshStatus,
        combine(operations, operator) { o, op -> o to op },
        clock
    ) { data, (f, q), refresh, (ops, op), now ->
        buildState(data, f, q, refresh, ops, op, now)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RobotUiState())

    init {
        // Carga inicial controlada: una sola vez por ViewModel, no por recomposición ni por rotación.
        refresh()
    }

    fun onQueryChange(text: String) { saved[KEY_QUERY] = text }

    fun onFilterChange(value: FleetFilter) { saved[KEY_FILTER] = value }

    fun refresh() {
        if (refreshStatus.value.running) return
        refreshStatus.update { it.copy(running = true) }
        viewModelScope.launch {
            try {
                repository.actualizarFlota()
                refreshStatus.value = RefreshStatus(running = false, error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refreshStatus.value = RefreshStatus(running = false, error = describe(e))
            }
        }
    }

    /**
     * Procesa la acción. Valida de nuevo las cuatro condiciones con los datos actuales,
     * aunque el botón ya esté deshabilitado. Se ejecuta en el hilo principal, así que
     * marcar "en curso" antes de lanzar la corrutina evita duplicados.
     */
    fun requestOperation(robotId: String) {
        val robot = stored.value.robots?.firstOrNull { it.id == robotId } ?: return
        val inFlight = operations.value[robotId] is OperationState.InFlight
        val reason = FleetRules.blockReason(robot, System.currentTimeMillis(), inFlight)
        if (reason != null) {
            if (!inFlight) operations.update { it + (robotId to OperationState.Blocked(reason)) }
            return
        }
        operations.update { it + (robotId to OperationState.InFlight) }
        viewModelScope.launch {
            val result = try {
                val reply = repository.solicitarOperacion(robotId)
                if (reply.accepted) OperationState.Accepted(reply.detail)
                else OperationState.Rejected(reply.detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No se reenvía: no sabemos si el gateway la recibió.
                OperationState.Unknown(describe(e))
            }
            operations.update { it + (robotId to result) }
        }
    }

    fun consultarOperador() {
        if (operator.value is OperatorState.Loading) return
        operator.value = OperatorState.Loading
        viewModelScope.launch {
            operator.value = try {
                OperatorState.Loaded(repository.consultarOperador())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OperatorState.Failed("No se pudo consultar el operador (${describe(e)}).")
            }
        }
    }

    private fun buildState(
        data: Stored,
        filter: FleetFilter,
        query: String,
        refresh: RefreshStatus,
        ops: Map<String, OperationState>,
        operatorState: OperatorState,
        now: Long
    ): RobotUiState {
        val robots = data.robots.orEmpty()
        val fleetState = when {
            data.robots == null -> FleetState.INITIAL_LOADING          // todavía leyendo Room
            robots.isNotEmpty() -> FleetState.CONTENT
            data.lastSuccessAt != null -> FleetState.EMPTY_CONFIRMED  // un 200 con lista vacía
            refresh.error != null && !refresh.running -> FleetState.ERROR_NO_DATA
            else -> FleetState.INITIAL_LOADING
        }
        val visible = robots
            .filter { filter == FleetFilter.ALL || FleetRules.isCritical(it) }
            .filter {
                query.isBlank() || it.name.contains(query, ignoreCase = true) ||
                    it.id.contains(query, ignoreCase = true)
            }
            .map { robot ->
                val op = ops[robot.id]
                RobotItem(
                    robot = robot,
                    critical = FleetRules.isCritical(robot),
                    ageSeconds = robot.ageSeconds(now),
                    blockReason = FleetRules.blockReason(robot, now, op is OperationState.InFlight),
                    operation = op
                )
            }
        return RobotUiState(
            fleetState = fleetState,
            items = visible,
            totalRobots = robots.size,
            filter = filter,
            query = query,
            refreshing = refresh.running,
            refreshError = refresh.error,
            lastSuccessAt = data.lastSuccessAt,
            operator = operatorState
        )
    }

    private fun describe(e: Throwable): String = when (e) {
        is HttpException -> "error HTTP ${e.code()}"
        is SocketTimeoutException -> "tiempo de espera agotado"
        is IOException -> e.message?.takeIf { it.contains("mock_config") } ?: "falla de comunicación"
        else -> "error inesperado (${e.javaClass.simpleName})"
    }

    private companion object {
        const val KEY_FILTER = "filter"
        const val KEY_QUERY = "query"
    }
}
