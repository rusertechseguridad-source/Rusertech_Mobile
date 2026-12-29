package com.rusertech.mobile.data.local.prefs

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rusertech.mobile.data.local.db.AppDatabase
import com.rusertech.mobile.data.local.db.ConfigDao
import com.rusertech.mobile.data.local.db.ConfigEntity
import com.rusertech.mobile.util.SecureStore
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Las credenciales pasan de DataStore a la tabla `config` sin perderse: el
 * código de activación es de un solo uso. Un solo recorrido, porque DataStore
 * admite una única instancia por archivo en el proceso.
 */
@RunWith(RobolectricTestRunner::class)
class CredentialMoveTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        mockkObject(SecureStore)
        every { SecureStore.encrypt(any()) } answers { "enc:" + firstArg<String>() }
        every { SecureStore.decrypt(any()) } answers { SecureStore.Decrypted.Ok(firstArg<String>().removePrefix("enc:")) }
    }

    @After fun teardown() { db.close(); unmockkObject(SecureStore) }

    /** La base falla en la escritura número [failAt]. */
    private class FlakyDao(private val real: ConfigDao, var failAt: Int) : ConfigDao by real {
        override suspend fun put(row: ConfigEntity) {
            if (--failAt == 0) throw SQLiteException("disco lleno")
            real.put(row)
        }
    }

    /**
     * En Windows el reemplazo del archivo de DataStore puede ser rechazado un
     * instante (antivirus leyéndolo). En Android no pasa.
     */
    private suspend fun <T> retrying(block: suspend () -> T): T {
        repeat(20) {
            try { return block() } catch (_: java.nio.file.AccessDeniedException) { kotlinx.coroutines.delay(50) }
        }
        return block()
    }

    @Test fun credentialsSurviveTheMoveAndAreRemovedOnlyOnRequest() = runBlocking {
        // Lo que deja instalado la versión anterior.
        val job = Job()
        val old = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            context.preferencesDataStoreFile("rusertech_prefs")
        }
        retrying {
            old.edit {
                it[stringPreferencesKey("activation_id_enc")] = "enc:codigo"
                it[stringPreferencesKey("asset_id_enc")] = "enc:7"
                it[stringPreferencesKey("device_token_enc")] = "enc:token"
            }
        }
        job.cancelAndJoin()

        // La base falla a mitad de la mudanza: no se borró nada del origen.
        val flaky = UserPreferences(context, FlakyDao(db.configDao(), failAt = 2))
        assertTrue(flaky.hasActivation.first())
        assertEquals("el segundo intento la completa", "codigo", retrying { flaky.activationId() })

        // Proceso nuevo, ya con todo en `config`.
        val prefs = UserPreferences(context, db.configDao())
        assertTrue(prefs.hasActivation.first())
        assertTrue(retrying { prefs.isDeviceActivated() })
        assertEquals("codigo", retrying { prefs.activationId() })
        assertEquals("7", retrying { prefs.assetId() })
        assertEquals("enc:codigo", db.configDao().get("activationID"))

        // Keystore ocupado: el assetID no se da por perdido.
        every { SecureStore.decrypt(any()) } returns SecureStore.Decrypted.Transient
        assertTrue(retrying { prefs.hasAssetId() })

        // El aviso de un reinicio no pasa a otro cliente ni a otro conductor.
        val cut = com.rusertech.mobile.util.RebootCut(1L, 2L, blocked = false)
        retrying { prefs.setRebootCut(cut) }
        assertEquals(cut, prefs.rebootCut.first())
        retrying { prefs.clearPreviousClient() }
        assertNull(prefs.rebootCut.first())
        retrying { prefs.setRebootCut(cut) }

        // Baja del teléfono: no queda nada.
        retrying { prefs.clearDevice() }
        assertNull(prefs.rebootCut.first())
        assertNull(retrying { prefs.activationId() })
        assertNull(retrying { prefs.assetId() })
        assertFalse(retrying { prefs.hasAssetId() })
        assertFalse(prefs.hasActivation.first())
        assertFalse(retrying { UserPreferences(context, db.configDao()).isDeviceActivated() })
    }
}
