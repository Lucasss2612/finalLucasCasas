# Solución — Robot Operations Monitor

## Arquitectura (consigna 1)

```
RobotScreen (Compose, sin estado propio)
   ↑ RobotUiState (StateFlow, collectAsStateWithLifecycle)   ↓ acciones (refresh, filtro, búsqueda, solicitar, operador)
RobotViewModel  ── reglas: domain/FleetRules (Kotlin puro)
   ↓
RobotRepository ── Room (fuente de verdad de la flota) + Retrofit (mock / operador)
```

| Archivo | Responsabilidad |
|---|---|
| `MainActivity.kt` | Obtiene el ViewModel con `by viewModels()` y muestra `RobotRoute`. |
| `ui/RobotScreen.kt` | UI declarativa: muestra `RobotUiState` y envía eventos. No toca Retrofit ni Room. |
| `ui/RobotViewModel.kt` | Estado observable (`StateFlow`), carga inicial en `init`, filtro y búsqueda en `SavedStateHandle`, validación de solicitudes y resultados. |
| `domain/Robot.kt` | Modelo `Robot` y `FleetRules` (crítico y motivo de bloqueo), sin Android. |
| `data/RobotRepository.kt` | Único acceso a datos: observa Room, reemplaza la flota en una transacción, POST de operaciones y consulta de operador. |
| `local/RobotDatabase.kt` | Entity, DAO y Database integrados; tabla `sync_info` (versión 2 con migración). |
| `mock/`, `remote/` | Sin cambios: el mecanismo del mock se conserva. |

- La carga inicial se hace **una vez** en el `init` del ViewModel. No hay `LaunchedEffect` que consulte, así que ni la recomposición ni la rotación disparan consultas nuevas.
- La consulta de operador también pasó al repositorio. La UI solo muestra `OperatorState`.

## Persistencia y fallos (consigna 2)

- La UI observa `dao.observarTodos()`. Room es la **fuente de verdad**.
- `actualizarFlota()` hace primero el GET. **Si falla, lanza la excepción antes de tocar la base**, así que la última información válida se conserva.
- Si el GET funciona: `withTransaction { eliminarTodos(); insertarTodos(); guardarSync() }`. El reemplazo es **atómico**: si algo falla, se revierte completo. Una lista vacía válida deja la flota vacía.
- `sync_info.lastSuccessAt` distingue los cuatro casos, también después de la muerte del proceso:

| Caso | Condición |
|---|---|
| Carga inicial | Room todavía no se leyó, o nunca hubo una consulta exitosa y no hay error |
| Flota vacía confirmada | Sin robots y con `lastSuccessAt` (hubo un 200 con `[]`) |
| Error sin datos | Sin robots, sin `lastSuccessAt` y la última consulta falló |
| Error con datos | Hay robots y la última consulta falló: se muestran con el aviso y la hora del último dato válido |

## Filtro reactivo (consigna 3)

- Un switch alterna entre **Todos** y **Solo críticos**. Crítico es `status == "ERROR" || battery < 20`, es decir, 20 % **no** es crítico.
- La lista se arma con `combine(flota de Room, filtro, búsqueda, …)`: se actualiza al cambiar el filtro y al cambiar la flota.
- El filtro y la búsqueda están en `SavedStateHandle`: sobreviven a la rotación y a la muerte del proceso.

## Solicitudes (consigna 4)

- `FleetRules.blockReason` exige las cuatro condiciones a la vez: IDLE, batería ≥ 20, `now - updatedAt ≤ 30 s` y ninguna solicitud en curso para ese robot.
- Se usa en dos lugares:
  - para habilitar el botón y mostrar el motivo;
  - **otra vez en `requestOperation`**, al procesar la acción, con los datos actuales de Room.
- **Sin duplicados:** el estado `InFlight` se marca en el hilo principal antes de lanzar la corrutina. Un segundo toque ve `InFlight` y se ignora.
- **Estados posibles:**
  - en curso;
  - **aceptada** (con la aclaración de que no confirma la ejecución física);
  - **rechazada** (con el motivo del gateway);
  - **resultado desconocido** (timeout o falla de comunicación: no se sabe si llegó);
  - **no enviada** (bloqueada por validación).
- **No hay reenvíos automáticos:** nada vuelve a mandar solicitudes al rotar, al reiniciar ni al recuperar la conexión. Los resultados viven en el ViewModel (`viewModelScope`) y siguen disponibles al volver de segundo plano.
- La antigüedad se recalcula cada segundo con un reloj del ViewModel, así que un robot se bloquea solo cuando pasa los 30 s.

## Cómo probar con los escenarios

Cambiar el escenario sin recompilar (PowerShell, en la carpeta del proyecto, con la app Debug instalada):

```powershell
.\cambiar-mock.ps1 -Archivo escenarios\normal.json -Adb "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
```

Después tocar **Actualizar** (o **Solicitar operación**).

| # | Escenario | Qué hacer | Resultado esperado |
|---|---|---|---|
| 1 | `normal` | Abrir la app | Carga inicial y 3 robots. R01 habilitado; R02 bloqueado (15 %); R03 bloqueado (ERROR) |
| 2 | `normal` | Activar "Solo críticos" y rotar | R02 y R03 ("2 de 3"); el filtro sigue activo después de rotar |
| 3 | `threshold` | Actualizar con el filtro activo | R02 al 20 % deja de ser crítico y se habilita: queda solo R03 |
| 4 | `low_battery` / `recovered` | Actualizar con el filtro activo | La lista cambia sola con los datos nuevos |
| 5 | `operation_rejected` | Solicitar en R01 | "Rechazada: …" |
| 6 | `normal` (ACCEPTED) | Solicitar en R01 y tocar varias veces | Un solo POST; "en curso" y después "Aceptada…" |
| 7 | `operation_timeout` | Solicitar en R01 | "Resultado desconocido…", sin reenvío |
| 8 | `working` / `stale` | Actualizar | R01 bloqueado: "Estado WORKING" / "Telemetría de 60 s" |
| 9 | `http_error` / `timeout` | Actualizar con datos | Aviso de error y se conservan los datos guardados |
| 10 | `empty` | Actualizar | "Flota vacía confirmada" |
| 11 | `http_error` | Cerrar la app (proceso) y volver a abrir | Se ven los últimos datos válidos y el error de la nueva consulta |
| 12 | `http_error` sin datos | Ajustes → Apps → Robot Operations Monitor → Almacenamiento → **Borrar datos**; cargar `http_error` con el script; abrir la app | "No se pudo obtener la flota… no hay datos guardados" (error sin datos) |
| 13 | `operator_mock` | Consultar operador | "Mock local: Operador de laboratorio (demo)" |

## Limitaciones declaradas

- Las solicitudes operativas no se persisten a través de la muerte del proceso (no lo exige la consigna).
- La validación es del lado del cliente. El gateway real tendría que validar de nuevo.
- La aceptación del gateway no prueba la ejecución física.
