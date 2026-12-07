package ru.stereosplit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import ru.stereosplit.audio.Receiver
import ru.stereosplit.audio.Transmitter

enum class Role { NONE, TX, RX }

data class UiState(
    val running: Boolean = false,
    val role: Role = Role.NONE,
    val localIp: String? = null,
    val error: String? = null,
    val tx: Transmitter.TxStats? = null,
    val rx: Receiver.RxStats? = null,
)

/** Process-wide state shared by the service (writer) and the Compose screen (reader). */
object StereoState {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun update(transform: (UiState) -> UiState) {
        _state.update(transform)
    }
}
