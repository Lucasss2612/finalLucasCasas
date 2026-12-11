package ar.edu.dai.robotmonitor.domain

/** Modelo de dominio: lo que la UI y las reglas conocen de un robot. */
data class Robot(
    val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long // epoch ms de la muestra
) {
    fun ageSeconds(now: Long): Long = ((now - updatedAt) / 1000L).coerceAtLeast(0)
}

data class OperatorInfo(val origin: String, val name: String, val username: String)

/** Reglas puras (sin Android): se usan para habilitar el botón y al procesar la acción. */
object FleetRules {
    const val MIN_BATTERY = 20
    const val MAX_TELEMETRY_AGE_MS = 30_000L

    /** Crítico: estado ERROR o batería estrictamente menor a 20 %. */
    fun isCritical(robot: Robot): Boolean = robot.status == "ERROR" || robot.battery < MIN_BATTERY

    /**
     * Devuelve el motivo por el que NO se puede solicitar una operación, o null si se puede.
     * Deben cumplirse a la vez: IDLE, batería >= 20 %, telemetría <= 30 s y nada en curso.
     */
    fun blockReason(robot: Robot, now: Long, requestInFlight: Boolean): String? {
        val ageMs = now - robot.updatedAt
        return when {
            requestInFlight -> "Ya hay una solicitud en curso para ${robot.id}."
            robot.status != "IDLE" -> "Estado ${robot.status}: solo se puede solicitar en IDLE."
            robot.battery < MIN_BATTERY -> "Batería ${robot.battery} %: se necesita al menos $MIN_BATTERY %."
            ageMs > MAX_TELEMETRY_AGE_MS ->
                "Telemetría de ${ageMs / 1000} s: debe tener 30 s o menos. Actualizá la flota."
            else -> null
        }
    }
}
