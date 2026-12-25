package cz.marsian.bambutv.data.session

import cz.marsian.bambutv.data.configuration.InvalidStoredConfiguration
import cz.marsian.bambutv.data.configuration.PrinterConfiguration
import cz.marsian.bambutv.data.configuration.PrinterConfigurationRepository
import cz.marsian.bambutv.data.configuration.StoredCredentialUnavailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class SavedPrinter(val host: String, val serial: String)

internal data class PrinterSetupState(
    val saved: SavedPrinter? = null,
    val busy: Boolean = true,
    val canForget: Boolean = false,
    val error: String? = null,
)

/** Main-thread setup operations. Only the coordinator controls session intent. */
internal class PrinterSetup(
    private val repository: PrinterConfigurationRepository,
    private val coordinator: PrinterSessionCoordinator,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(PrinterSetupState())
    val state = mutableState.asStateFlow()
    private var savedConfiguration: PrinterConfiguration? = null

    init {
        val startupGeneration = coordinator.state.value.generation
        scope.launch {
            try {
                repository.load()?.validated()?.let { configuration ->
                    publish(configuration)
                    if (coordinator.state.value.generation == startupGeneration) {
                        coordinator.connectBoth(configuration)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.value = PrinterSetupState(
                    canForget = true,
                    error = when (error) {
                        is InvalidStoredConfiguration, is IllegalArgumentException ->
                            "Saved printer configuration is invalid. Enter the printer details again or forget it."
                        is StoredCredentialUnavailable ->
                            "Saved LAN access code cannot be unlocked. Enter the printer details again or forget it."
                        else -> "Could not read the saved printer configuration."
                    },
                )
            } finally {
                mutableState.value = mutableState.value.copy(busy = false)
            }
        }
    }

    fun saveAndConnect(host: String, serial: String, accessCode: String) {
        if (state.value.busy) return
        val saved = savedConfiguration
        val code = if (accessCode.isEmpty() && host.trim() == saved?.host && serial.trim() == saved.serial) {
            saved.accessCode
        } else accessCode
        val configuration = try {
            PrinterConfiguration(host, serial, code).validated()
        } catch (error: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(error = error.message)
            return
        }
        val previousIntent = coordinator.state.value.generation
        runStorageOperation("Could not save the printer securely. Check device storage and try again.") {
            repository.save(configuration)
            publish(configuration)
            if (coordinator.state.value.generation == previousIntent) {
                coordinator.connectBoth(configuration)
            }
        }
    }

    fun connectSaved() {
        if (!state.value.busy) savedConfiguration?.let(coordinator::connectBoth)
    }

    fun forget() {
        runStorageOperation("Could not forget the printer. Check device storage and try again.") {
            repository.delete()
            coordinator.forgetConfiguration()
            publish(null)
        }
    }

    private fun publish(configuration: PrinterConfiguration?) {
        savedConfiguration = configuration
        mutableState.value = mutableState.value.copy(
            saved = configuration?.let { SavedPrinter(it.host, it.serial) },
            canForget = configuration != null,
        )
    }

    private fun runStorageOperation(errorMessage: String, operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutableState.value = mutableState.value.copy(busy = true, error = null)
        scope.launch {
            try {
                operation()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(error = errorMessage)
            } finally {
                mutableState.value = mutableState.value.copy(busy = false)
            }
        }
    }
}
