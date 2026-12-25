package cz.marsian.bambutv.data.configuration

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal interface PrinterConfigurationRepository {
    suspend fun load(): PrinterConfiguration?
    suspend fun save(configuration: PrinterConfiguration)
    suspend fun delete()
}

internal class InvalidStoredConfiguration : Exception()
internal class StoredCredentialUnavailable : Exception()

internal class DataStorePrinterConfigurationRepository(
    private val store: DataStore<Preferences>,
    private val cipher: CredentialCipher,
) : PrinterConfigurationRepository {
    override suspend fun load(): PrinterConfiguration? = withContext(Dispatchers.IO) {
        val record = store.data.first()
        if (record.asMap().isEmpty()) return@withContext null
        try {
            if (record[CORRUPTED] == true) throw InvalidStoredConfiguration()
            val host = record[HOST] ?: throw InvalidStoredConfiguration()
            val serial = record[SERIAL] ?: throw InvalidStoredConfiguration()
            val encrypted = record[ENCRYPTED_CODE] ?: throw InvalidStoredConfiguration()
            PrinterConfiguration(host, serial, cipher.decrypt(host, serial, encrypted)).validated()
        } catch (_: IllegalArgumentException) {
            throw InvalidStoredConfiguration()
        } catch (_: ClassCastException) {
            throw InvalidStoredConfiguration()
        } catch (_: AEADBadTagException) {
            throw InvalidStoredConfiguration()
        } catch (_: GeneralSecurityException) {
            throw StoredCredentialUnavailable()
        }
    }

    override suspend fun save(configuration: PrinterConfiguration) {
        val validated = configuration.validated()
        store.edit { record ->
            val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(validated) }
            record.clear()
            record[HOST] = validated.host
            record[SERIAL] = validated.serial
            record[ENCRYPTED_CODE] = encrypted
        }
    }

    override suspend fun delete() {
        store.edit { it.clear() }
    }

    companion object {
        private val HOST = stringPreferencesKey("printer_address")
        private val SERIAL = stringPreferencesKey("printer_serial")
        private val ENCRYPTED_CODE = stringPreferencesKey("encrypted_access_code_v1")
        private val CORRUPTED = booleanPreferencesKey("corrupted_record")

        private var instance: DataStorePrinterConfigurationRepository? = null

        @Synchronized
        fun get(context: Context): DataStorePrinterConfigurationRepository =
            instance ?: DataStorePrinterConfigurationRepository(
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { preferencesOf(CORRUPTED to true) },
                    produceFile = {
                        File(context.applicationContext.noBackupFilesDir, "printer.preferences_pb")
                    },
                ),
                AndroidCredentialKeys().cipher(),
            ).also { instance = it }
    }
}
