package com.nyx.nyxchat.ui.biometrics

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.usecase.EnableBiometricsUseCase
import com.nyx.nyxchat.domain.auth.usecase.EnrollBiometricWrapUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricEnrolCipherUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.crypto.Cipher
import javax.inject.Inject

data class BiometricsUiState(
    val isLoading: Boolean = false,
    val isBiometricsEnabled: Boolean = false,
    val setupComplete: Boolean = false,
    /** The text of what went wrong, as a string resource; the banner shows it, this keeps it for the screen. */
    @StringRes val errorRes: Int? = null,
    /** The encrypt cipher the enrolment prompt's `CryptoObject` wraps; null when no prompt is due. */
    val enrolCipher: Cipher? = null,
    /** True when the cipher or the wrap failed, so the screen can say so. */
    val enrolFailed: Boolean = false,
    /** True when the failure is that this device's biometric keys do not work at all. */
    val enrolUnsupported: Boolean = false,
)

@HiltViewModel
class BiometricsViewModel
@Inject
constructor(
    private val enableBiometricsUseCase: EnableBiometricsUseCase,
    private val prepareBiometricEnrolCipher: PrepareBiometricEnrolCipherUseCase,
    private val enrollBiometricWrap: EnrollBiometricWrapUseCase,
) : BaseViewModel() {
    private companion object {
        val logger = Logger.taggedLogger<BiometricsViewModel>()
    }

    private val _uiState = MutableStateFlow(BiometricsUiState())
    val uiState: StateFlow<BiometricsUiState> = _uiState.asStateFlow()

    private val _setupState = MutableStateFlow<OperationState<Unit>>(OperationState.Idle)
    val setupState: StateFlow<OperationState<Unit>> = _setupState.asStateFlow()

    fun setBiometricsEnabled(enabled: Boolean) {
        launchWithErrorHandling(onError = { _uiState.value = _uiState.value.copy(isLoading = false) }) {
            _uiState.value = _uiState.value.copy(isLoading = true, errorRes = null)

            when (val result = enableBiometricsUseCase(EnableBiometricsUseCase.Params(enabled))) {
                is EnableBiometricsUseCase.Result.Success -> {
                    _uiState.value =
                        _uiState.value.copy(
                            isLoading = false,
                            isBiometricsEnabled = enabled,
                            setupComplete = true,
                        )
                    _setupState.value = OperationState.Success(Unit)
                }
                is EnableBiometricsUseCase.Result.Error -> {
                    _uiState.value =
                        _uiState.value.copy(
                            isLoading = false,
                            errorRes = R.string.biometrics_setup_failed,
                        )
                    showBanner(AppError.ActionFailed(message = "Biometrics step failed", messageResId = R.string.biometrics_setup_failed))
                    _setupState.value = OperationState.Error(result.message)
                }
            }
        }
    }

    fun enableBiometrics() {
        setBiometricsEnabled(true)
    }

    /**
     * Prepares the encrypt cipher the enrolment prompt authorises. During onboarding the data keys
     * are in the key gate, because PIN setup loaded them.
     */
    fun requestEnrolment() {
        launchWithErrorHandling(onError = { _uiState.value = _uiState.value.copy(enrolFailed = true) }) {
            _uiState.value = _uiState.value.copy(enrolFailed = false)
            when (val prepared = prepareBiometricEnrolCipher()) {
                is PrepareBiometricEnrolCipherUseCase.Result.Ready ->
                    _uiState.value = _uiState.value.copy(enrolCipher = prepared.cipher)
                PrepareBiometricEnrolCipherUseCase.Result.Error, PrepareBiometricEnrolCipherUseCase.Result.NotNow ->
                    _uiState.value = _uiState.value.copy(enrolFailed = true)
                PrepareBiometricEnrolCipherUseCase.Result.Unsupported ->
                    _uiState.value = _uiState.value.copy(enrolFailed = true, enrolUnsupported = true)
            }
        }
    }

    /** The prompt ended without a success: the cipher is spent. */
    fun onEnrolmentEnded() {
        _uiState.value = _uiState.value.copy(enrolCipher = null)
    }

    /** The prompt succeeded: wrap the keys under its authorised [cipher], then turn biometrics on. */
    fun onEnrolmentSucceeded(cipher: Cipher?) {
        launchWithErrorHandling(onError = { _uiState.value = _uiState.value.copy(enrolFailed = true) }) {
            _uiState.value = _uiState.value.copy(enrolCipher = null)
            logger.d("Biometric enrolment prompt succeeded; wrapping the keys")
            val result = if (cipher != null) enrollBiometricWrap(EnrollBiometricWrapUseCase.Params(cipher)) else EnrollBiometricWrapUseCase.Result.Error
            when (result) {
                EnrollBiometricWrapUseCase.Result.Success -> enableBiometrics()
                EnrollBiometricWrapUseCase.Result.Error -> _uiState.value = _uiState.value.copy(enrolFailed = true)
                EnrollBiometricWrapUseCase.Result.Unsupported -> _uiState.value = _uiState.value.copy(enrolFailed = true, enrolUnsupported = true)
            }
        }
    }

    fun skipBiometrics() {
        logger.d("Biometric enrolment skipped")
        setBiometricsEnabled(false)
    }
}
