package ar.edu.dai.robotmonitor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Punto de entrada: recolecta el estado respetando el ciclo de vida. */
@Composable
fun RobotRoute(viewModel: RobotViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    RobotScreen(
        state = state,
        onRefresh = viewModel::refresh,
        onQueryChange = viewModel::onQueryChange,
        onFilterChange = viewModel::onFilterChange,
        onRequest = viewModel::requestOperation,
        onConsultarOperador = viewModel::consultarOperador
    )
}

/** Pantalla sin estado propio: solo muestra RobotUiState y comunica acciones. */
@Composable
fun RobotScreen(
    state: RobotUiState,
    onRefresh: () -> Unit,
    onQueryChange: (String) -> Unit,
    onFilterChange: (FleetFilter) -> Unit,
    onRequest: (String) -> Unit,
    onConsultarOperador: () -> Unit
) {
    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Robot Operations Monitor", style = MaterialTheme.typography.headlineSmall)
                Text("DAI · Final práctico", style = MaterialTheme.typography.labelMedium)
            }
            item { OperatorCard(state.operator, onConsultarOperador) }
            item {
                OutlinedTextField(
                    value = state.query, onValueChange = onQueryChange,
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Solo críticos")
                        Text("ERROR o batería < 20 %", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = state.filter == FleetFilter.CRITICAL,
                        onCheckedChange = { onFilterChange(if (it) FleetFilter.CRITICAL else FleetFilter.ALL) }
                    )
                }
            }
            item {
                Button(onClick = onRefresh, enabled = !state.refreshing,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                FleetStatus(state)
            }
            if (state.fleetState == FleetState.CONTENT) {
                item {
                    val label = if (state.filter == FleetFilter.CRITICAL)
                        "Robots críticos: ${state.items.size} de ${state.totalRobots}"
                    else "Robots: ${state.items.size}"
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
                if (state.items.isEmpty()) {
                    item { Text("Ningún robot coincide con el filtro o la búsqueda.") }
                }
                items(state.items, key = { it.robot.id }) { item ->
                    RobotCard(item, onRequest = { onRequest(item.robot.id) })
                }
            }
        }
    }
}

@Composable
private fun FleetStatus(state: RobotUiState) {
    val hora = state.lastSuccessAt?.let { formatHora(it) }
    val (text, isError) = when (state.fleetState) {
        FleetState.INITIAL_LOADING -> "Cargando la flota por primera vez…" to false
        FleetState.ERROR_NO_DATA ->
            "No se pudo obtener la flota (${state.refreshError}) y no hay datos guardados. Tocá Actualizar para reintentar." to true
        FleetState.EMPTY_CONFIRMED ->
            if (state.refreshError != null)
                "Error al actualizar (${state.refreshError}). Último dato válido: flota vacía, confirmada a las $hora." to true
            else "Flota vacía confirmada por el servidor ($hora)." to false
        FleetState.CONTENT ->
            if (state.refreshError != null)
                "Error al actualizar (${state.refreshError}). Se muestran los datos guardados de las $hora." to true
            else "Datos actualizados a las $hora." to false
    }
    Text(text, color = if (isError) MaterialTheme.colorScheme.error else Color.Unspecified,
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun OperatorCard(state: OperatorState, onConsultar: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Operador", style = MaterialTheme.typography.titleSmall)
            val loading = state is OperatorState.Loading
            OutlinedButton(onClick = onConsultar, enabled = !loading) { Text("Consultar operador") }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val text = when (state) {
                OperatorState.Idle -> "Sin consulta"
                OperatorState.Loading -> "Consultando operador..."
                is OperatorState.Loaded -> "${state.info.origin}: ${state.info.name} (${state.info.username})"
                is OperatorState.Failed -> state.message
            }
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RobotCard(item: RobotItem, onRequest: () -> Unit) {
    val robot = item.robot
    val colors = if (item.critical)
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    else CardDefaults.cardColors()
    Card(Modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium)
            Text("Sector: ${robot.sector}")
            Text("Estado: ${robot.status} · Batería: ${robot.battery} %" +
                if (item.critical) " · ⚠ CRÍTICO" else "")
            LinearProgressIndicator(progress = (robot.battery / 100f).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth())
            Text("Antigüedad de la telemetría: ${item.ageSeconds} s",
                style = MaterialTheme.typography.bodySmall)
            Button(onClick = onRequest, enabled = item.canRequest, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
            item.blockReason?.let {
                Text("No disponible: $it", style = MaterialTheme.typography.bodySmall)
            }
            item.operation?.let { OperationText(it) }
        }
    }
}

@Composable
private fun OperationText(op: OperationState) {
    val (text, isError) = when (op) {
        OperationState.InFlight -> "Solicitud en curso…" to false
        is OperationState.Accepted ->
            "Aceptada: ${op.detail}. La aceptación no confirma que se haya ejecutado." to false
        is OperationState.Rejected -> "Rechazada: ${op.detail}." to true
        is OperationState.Unknown ->
            "Resultado desconocido (${op.detail}). No se sabe si llegó: verificá el estado antes de volver a pedirla." to true
        is OperationState.Blocked -> "No se envió: ${op.reason}" to true
    }
    Text("Última solicitud: $text", style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else Color.Unspecified)
}

private fun formatHora(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
