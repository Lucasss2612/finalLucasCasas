package ar.edu.dai.robotmonitor.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "robots")
data class RobotEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long
)

/**
 * Marca de la última consulta exitosa. Permite distinguir "nunca se sincronizó"
 * (carga inicial o error sin datos) de "flota vacía confirmada", también después
 * de la muerte del proceso. Se escribe en la misma transacción que la flota.
 */
@Entity(tableName = "sync_info")
data class SyncInfo(
    @PrimaryKey val id: Int = 0,
    val lastSuccessAt: Long
)

@Dao
interface RobotDao {
    @Query("SELECT * FROM robots ORDER BY id")
    fun observarTodos(): Flow<List<RobotEntity>>

    @Query("DELETE FROM robots")
    suspend fun eliminarTodos()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertarTodos(robots: List<RobotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun guardarSync(info: SyncInfo)

    @Query("SELECT lastSuccessAt FROM sync_info WHERE id = 0")
    fun observarUltimaSync(): Flow<Long?>
}

@Database(entities = [RobotEntity::class, SyncInfo::class], version = 2, exportSchema = false)
abstract class RobotDatabase : RoomDatabase() {
    abstract fun robotDao(): RobotDao

    companion object {
        /** La versión 1 solo tenía la tabla robots: se agrega sync_info sin borrar datos. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_info` (`id` INTEGER NOT NULL, " +
                        "`lastSuccessAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
            }
        }

        @Volatile private var instance: RobotDatabase? = null
        fun get(context: Context): RobotDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext,
                RobotDatabase::class.java, "robots.db")
                .addMigrations(MIGRATION_1_2)
                .build().also { instance = it }
        }
    }
}
