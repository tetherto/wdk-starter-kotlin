package to.tether.wdk.starter

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import to.tether.wdk.core.WdkError
import to.tether.wdk.worklet.WdkCore
import java.math.BigDecimal
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Outlives every view model, so that a worklet can still be stopped from [WalletViewModel.onCleared]. */
private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

enum class Screen { Welcome, Create, Import, Home, Send, Receive, Sign }
enum class Network { ETH, BTC }

enum class TxStatus { PENDING, COMPLETED, FAILED, NOT_CONFIRMED }

/** Deadline of opening the wallet. The core gives that call none, because it changes the wallet. */
private val OPEN_WALLET_TIMEOUT = 30.seconds

/** Deadline of a send. The core gives `callMethod` none, because a method can move funds. */
private val SEND_TIMEOUT = 60.seconds

/** What a send card shows when the worklet gave no answer: the transaction may have gone out. */
internal const val SEND_NOT_CONFIRMED_MESSAGE = "No answer from the wallet. Check the explorer before sending again."

/**
 * Tells whether a failed send may still have gone out: the worklet stopped or the deadline
 * passed while it was handling the call, so no answer says what happened.
 *
 * @param error The error thrown by the send.
 * @return `true` when the transaction must be shown as not confirmed and not sent again.
 */
internal fun isSendOutcomeUnknown(error: Throwable): Boolean =
    error is WdkError.Timeout || error is WdkError.WorkletStopped

/**
 * The text of an error as the app shows it.
 *
 * @param error The error thrown by a call on the core.
 * @return `"timed out"` for a passed deadline. For an error of the worklet, its message after
 *   the name of the error and, when the wallet gives one, the reason in brackets:
 *   `"TransactionError (INSUFFICIENT_BALANCE): ..."`. A plain `Error` with no reason is shown
 *   by its message alone, as every other error is.
 */
internal fun errorText(error: Throwable): String = when (error) {
    is WdkError.Timeout -> "timed out"
    is WdkError.Worklet -> {
        val reason = error.reason
        when {
            reason != null -> "${error.name} ($reason): ${error.message}"
            error.name != "Error" -> "${error.name}: ${error.message}"
            else -> error.message
        }
    }
    else -> error.message ?: error.toString()
}

internal fun isValidVerificationResult(result: Any): Boolean = result is Boolean && result

/**
 * Tells whether a failed wallet restore proves that the saved credentials are unusable.
 *
 * Only `DECRYPTION_FAILED` proves it: the saved key does not decrypt the saved seed. A key or
 * seed that is not valid base64 is answered with `BAD_REQUEST`, a code that configuration
 * errors share, so the saved wallet is kept then and the user decides.
 *
 * @param error The error thrown while restoring the wallet.
 * @return `true` only for a seed decryption failure; `false` for every other error.
 */
internal fun isUnusableCredentialsError(error: Throwable): Boolean =
    error is WdkError.Worklet && error.code == WdkError.Code.DECRYPTION_FAILED

/**
 * Tells whether a failed call shows that the worklet no longer holds the wallet: it stopped, or
 * a new worklet took its place and has no wallet yet.
 *
 * @param error The error thrown by a call that needs the wallet.
 * @return `true` when opening the saved wallet again can make the call work.
 */
internal fun isWalletLostError(error: Throwable): Boolean =
    error is WdkError.WorkletStopped ||
        (error is WdkError.Worklet && error.code == WdkError.Code.WDK_MANAGER_INIT)

/**
 * Tells whether a send amount is greater than zero.
 *
 * @param amount The amount to send, in the smallest unit (wei or satoshis).
 * @return `true` if the amount is positive; `false` for zero and negative amounts.
 */
internal fun isPositiveAmount(amount: String): Boolean =
    BigDecimal(amount) > BigDecimal.ZERO

/**
 * Tells whether a send costs more than the available balance.
 *
 * @param amount The amount to send, in the smallest unit (wei or satoshis).
 * @param balance The available balance, in the smallest unit.
 * @param fee The quoted network fee, in the smallest unit, or `null` to compare the amount alone.
 * @return `true` if the amount, plus the fee when given, is larger than the balance.
 */
internal fun exceedsBalance(amount: String, balance: String, fee: String? = null): Boolean =
    BigDecimal(amount) + BigDecimal(fee ?: "0") > BigDecimal(balance)

data class PendingTx(
    val id: String = UUID.randomUUID().toString(),
    val network: Network,
    val toAddress: String,
    val amount: String,
    var status: TxStatus = TxStatus.PENDING,
    var hash: String? = null,
    var error: String? = null
) {
    val explorerUrl: String?
        get() = when {
            status != TxStatus.COMPLETED || hash == null -> null
            network == Network.ETH -> "https://sepolia.etherscan.io/tx/$hash"
            else -> "https://blockbook.tbtc-1.zelcore.io/tx/$hash"
        }

    val statusLabel: String
        get() = when (status) {
            TxStatus.PENDING -> "Pending..."
            TxStatus.COMPLETED -> "Broadcast"
            TxStatus.FAILED -> "Failed: ${error ?: "Unknown"}"
            TxStatus.NOT_CONFIRMED -> "Not confirmed: ${error ?: "Unknown"}"
        }
}

data class WalletUiState(
    val currentScreen: Screen = Screen.Welcome,
    val seedPhrase: List<String> = emptyList(),
    val importWords: List<String> = List(12) { "" },
    val importError: Boolean = false,
    val toastMessage: String? = null,
    val toastIsSuccess: Boolean = false,
    val isLoading: Boolean = false,
    val statusText: String = "",
    val ethAddress: String = "",
    val ethBalance: String = "0",
    val btcAddress: String = "",
    val btcBalance: String = "0",
    val isWdkInitialized: Boolean = false,
    val sendNetwork: Network = Network.ETH,
    val sendAddress: String = "",
    val sendAmount: String = "",
    val pendingTransactions: List<PendingTx> = emptyList(),
    val quotedFeeEth: String? = null,
    val quotedFeeBtc: String? = null,
    val feeQuoteErrorEth: String? = null,
    val feeQuoteErrorBtc: String? = null,
    val restoreError: String? = null,
    val receiveNetwork: Network = Network.ETH,
    val signNetwork: Network = Network.ETH,
    val signMessage: String = "Login to MyDApp\nTimestamp: 1711036800\nNonce: a3f8c2",
    val signResult: String? = null,
    val verifyResult: Boolean? = null
)

class WalletViewModel(private val context: Context) : ViewModel() {
    private val _state = MutableStateFlow(WalletUiState())
    val state: StateFlow<WalletUiState> = _state.asStateFlow()

    private val prefs = context.getSharedPreferences("wdk_wallet", Context.MODE_PRIVATE)
    private var wdkCore: WdkCore? = null
    private var encryptionKey = ""
    private var encryptedSeed = ""
    private var isRefreshingBalance = false
    private val reopenLock = Mutex()
    private var walletGeneration = 0

    /** The operation the loading overlay waits for, so that its Cancel can end it. */
    private var overlayJob: Job? = null

    /** Deadline of the calls that only read: addresses, balances, fee quotes, signing and verifying. */
    private val readTimeout: Duration
        get() = WorkletDebug.readTimeout ?: WdkCore.DEFAULT_READ_TIMEOUT

    // NOTE: must be declared before the init block below — Kotlin runs property
    // initializers and init blocks in declaration order, and the restore coroutine
    // (launched on Dispatchers.Main.immediate) reads this synchronously during
    // construction. Declared after init, it would still be null at that point.
    private val wdkConfig = """
    {
      "networks": {
        "sepolia": {
            "blockchain": "sepolia",
            "config": {
            "chainId": 11155111,
              "provider": "https://ethereum-sepolia.publicnode.com"
            }
        },
        "bitcoin": {
          "blockchain": "bitcoin",
          "config": {
          "client": {
            "type": "blockbook-http",
            "clientConfig": {
              "url": "https://blockbook.tbtc-1.zelcore.io/api"
            }
          },
          "network": "testnet"
          }
        }
      }
    }
    """.trimIndent()

    init {
        val savedKey = prefs.getString("encryptionKey", null)
        val savedSeed = prefs.getString("encryptedSeed", null)
        if (!savedKey.isNullOrEmpty() && !savedSeed.isNullOrEmpty()) {
            encryptionKey = savedKey
            encryptedSeed = savedSeed
            restoreWallet()
        }
    }

    /**
     * Opens the saved wallet. A failure stays on the Welcome screen with Retry and Delete,
     * except a seed that the saved key does not decrypt: that wallet is deleted.
     */
    fun restoreWallet() {
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Restoring wallet...", restoreError = null) }
            try {
                val wdk = getOrCreateClient()
                openWallet(wdk)
                update { copy(isWdkInitialized = true) }
                showAddresses(wdk)
                update { copy(currentScreen = Screen.Home, isLoading = false, statusText = "") }
                fetchBalance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("WDK", "Wallet restore failed: ${describeForLog(e)}")
                if (isUnusableCredentialsError(e)) {
                    clearCredentials()
                    encryptionKey = ""
                    encryptedSeed = ""
                    update { copy(isLoading = false, statusText = "") }
                    showToast("Failed to restore wallet: ${errorText(e)}")
                } else {
                    update { copy(isLoading = false, statusText = "", restoreError = errorText(e)) }
                }
            }
        }
    }

    /** Everything the core says about an error, for the log. */
    private fun describeForLog(error: Throwable): String =
        if (error is WdkError.Worklet) {
            "code=${error.code.value} name=${error.name} reason=${error.reason} message=${error.message}"
        } else {
            error.message ?: error.toString()
        }

    private fun saveCredentials() {
        prefs.edit().putString("encryptionKey", encryptionKey).putString("encryptedSeed", encryptedSeed).apply()
    }

    private fun clearCredentials() {
        prefs.edit().clear().apply()
    }

    /** Takes the credentials back from what is saved, after an operation that did not finish. */
    private fun reloadCredentials() {
        encryptionKey = prefs.getString("encryptionKey", null).orEmpty()
        encryptedSeed = prefs.getString("encryptedSeed", null).orEmpty()
    }

    /**
     * Opens the wallet of the current credentials on the worklet, within [OPEN_WALLET_TIMEOUT].
     *
     * The worklet is cleared first: it keeps what an `initializeWDK` that failed, timed out or
     * was cancelled left on it.
     *
     * @throws WdkError.Timeout If the worklet does not answer in time.
     * @throws WdkError If the worklet rejects the credentials or the configuration.
     */
    private suspend fun openWallet(wdk: WdkCore) {
        withTimeoutOrNull(OPEN_WALLET_TIMEOUT) {
            // The first call after a worklet died may still fail; the next one starts a new worklet.
            try { wdk.dispose() } catch (_: WdkError) {}
            wdk.initializeWDK(encryptionKey = encryptionKey, encryptedSeed = encryptedSeed, config = wdkConfig)
        } ?: throw WdkError.Timeout()
    }

    /** Reads both addresses into the state. One that fails is left empty and reported. */
    private suspend fun showAddresses(wdk: WdkCore) {
        try {
            val ethAddr = wdk.getAddress(network = "sepolia", timeout = readTimeout)
            update { copy(ethAddress = ethAddr) }
        } catch (e: WdkError) {
            android.util.Log.w("WDK", "ETH address fetch failed: ${e.message}")
            showToast("Ethereum address: ${errorText(e)}")
        }
        try {
            val btcAddr = wdk.getAddress(network = "bitcoin", timeout = readTimeout)
            update { copy(btcAddress = btcAddr) }
        } catch (e: WdkError) {
            android.util.Log.w("WDK", "BTC address fetch failed: ${e.message}")
            showToast("Bitcoin address: ${errorText(e)}")
        }
    }

    /** Ends the operation the loading overlay waits for. What it had not saved yet is dropped. */
    fun cancelOperation() {
        val job = overlayJob ?: return
        overlayJob = null
        job.cancel()
        reloadCredentials()
        // A saved wallet that is not open stays in front of the user: creating or importing
        // another one would replace it.
        val unopenedWallet = encryptionKey.isNotEmpty() && !_state.value.isWdkInitialized
        update { copy(isLoading = false, statusText = "", restoreError = if (unopenedWallet) "Cancelled" else null) }
        showToast("Cancelled")
    }

    private fun getOrCreateClient(): WdkCore {
        return wdkCore ?: WorkletDebug.createCore(context).also { wdkCore = it }
    }

    /**
     * Makes a call that needs the wallet. When the worklet stopped or was replaced, the saved
     * wallet is opened again on the new worklet and the call is made once more.
     *
     * @param repeatAfterStop `false` for a call that may already have taken effect when the
     *   worklet stopped under it. The wallet is still opened again, and the error is thrown.
     * @throws WdkError If the call fails for another reason, fails again, or the wallet cannot
     *   be opened again.
     */
    private suspend fun <T> withWallet(repeatAfterStop: Boolean = true, call: suspend (WdkCore) -> T): T {
        val wdk = getOrCreateClient()
        val generation = walletGeneration
        try {
            return call(wdk)
        } catch (e: WdkError) {
            if (!isWalletLostError(e)) throw e
            reopenWallet(wdk, generation)
            if (e is WdkError.WorkletStopped && !repeatAfterStop) throw e
        }
        return call(wdk)
    }

    /** Opens the saved wallet on the current worklet, unless another call did so since [seenGeneration]. */
    private suspend fun reopenWallet(wdk: WdkCore, seenGeneration: Int) = reopenLock.withLock {
        if (walletGeneration != seenGeneration) return@withLock
        android.util.Log.w("WDK", "The worklet lost the wallet, opening it again")
        openWallet(wdk)
        walletGeneration++
        android.util.Log.i("WDK", "Wallet open again")
    }

    /** Debug builds only: kills the worklet, to show that the app opens the wallet again. */
    fun killWorkletForTesting() {
        val kill = WorkletDebug.killWorklet ?: return
        kill()
        android.util.Log.w("WDK", "Debug: worklet killed")
        showToast("Debug: worklet killed")
    }

    private fun update(transform: WalletUiState.() -> WalletUiState) {
        _state.value = _state.value.transform()
    }

    fun navigate(screen: Screen) {
        update { copy(currentScreen = screen) }
    }

    fun showToast(message: String, success: Boolean = false) {
        update { copy(toastMessage = message, toastIsSuccess = success) }
        viewModelScope.launch {
            delay(2500)
            if (_state.value.toastMessage == message) {
                update { copy(toastMessage = null) }
            }
        }
    }

    fun createWallet() {
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Generating seed phrase...") }
            try {
                val wdk = getOrCreateClient()
                val entropy = wdk.generateEntropyAndEncrypt(wordCount = 12)
                encryptionKey = entropy.encryptionKey
                encryptedSeed = entropy.encryptedSeedBuffer

                val mnemonic = wdk.getMnemonicFromEntropy(
                    encryptedEntropy = entropy.encryptedEntropyBuffer,
                    encryptionKey = entropy.encryptionKey
                )
                val words = mnemonic.trim().split(" ")
                saveCredentials()
                update { copy(seedPhrase = words, currentScreen = Screen.Create, isLoading = false, statusText = "") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reloadCredentials()
                update { copy(isLoading = false, statusText = "") }
                showToast("Error: ${errorText(e)}")
            }
        }
    }

    fun confirmSeedAndInitialize() {
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Initializing wallet...") }
            val wdk = getOrCreateClient()
            try {
                openWallet(wdk)
                update { copy(isWdkInitialized = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The seed stays on screen, so the user can try again.
                update { copy(isLoading = false, statusText = "") }
                showToast("WDK init failed: ${errorText(e)}")
                return@launch
            }

            showAddresses(wdk)
            update { copy(currentScreen = Screen.Home, isLoading = false, statusText = "") }
            fetchBalance()
            fetchFeeQuotes()
        }
    }

    fun updateImportWord(index: Int, word: String) {
        val words = _state.value.importWords.toMutableList()
        words[index] = word
        update { copy(importWords = words) }
    }

    fun pasteImportWords(clipText: String) {
        val words = clipText.trim().split("\\s+".toRegex())
        val importWords = _state.value.importWords.toMutableList()
        for (i in 0 until minOf(words.size, 12)) {
            importWords[i] = words[i].lowercase()
        }
        update { copy(importWords = importWords, importError = false) }
    }

    fun doImport() {
        val words = _state.value.importWords.map { it.trim().lowercase() }
        val filled = words.filter { it.isNotEmpty() }
        if (filled.size < 12) {
            update { copy(importError = true) }
            return
        }
        update { copy(importError = false) }

        val mnemonic = words.joinToString(" ")
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Importing wallet...") }
            val wdk = getOrCreateClient()
            try {
                val result = wdk.getSeedAndEntropyFromMnemonic(mnemonic = mnemonic)
                encryptionKey = result.encryptionKey
                encryptedSeed = result.encryptedSeedBuffer

                openWallet(wdk)
                // Saved only now: an import that fails or is cancelled leaves no wallet behind.
                saveCredentials()
                update { copy(isWdkInitialized = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("WDK", "Import failed: ${describeForLog(e)}")
                reloadCredentials()
                update { copy(isLoading = false, statusText = "") }
                showToast("Import failed: ${errorText(e)}")
                return@launch
            }

            showAddresses(wdk)
            update { copy(currentScreen = Screen.Home, isLoading = false, statusText = "") }
            fetchBalance()
            fetchFeeQuotes()
        }
    }

    fun fetchBalance() {
        if (!_state.value.isWdkInitialized || wdkCore == null || isRefreshingBalance) return
        isRefreshingBalance = true
        viewModelScope.launch {
            try {
                // An address that timed out when the wallet was opened is read again here.
                if (_state.value.ethAddress.isEmpty() || _state.value.btcAddress.isEmpty()) {
                    showAddresses(getOrCreateClient())
                }
                try {
                    val ethBal = withWallet { it.getBalance(network = "sepolia", timeout = readTimeout) }
                    update { copy(ethBalance = ethBal) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("WDK", "ETH balance fetch failed: ${e.message}")
                    if (e is WdkError.Timeout) showToast("ETH balance: timed out")
                }
                try {
                    val btcBal = withWallet { it.getBalance(network = "bitcoin", timeout = readTimeout) }
                    update { copy(btcBalance = btcBal) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("WDK", "BTC balance fetch failed: ${e.message}")
                    if (e is WdkError.Timeout) showToast("BTC balance: timed out")
                }
            } finally {
                isRefreshingBalance = false
            }
        }
    }

    fun fetchFeeQuotes() {
        if (!_state.value.isWdkInitialized || wdkCore == null) return
        val zeroPadAddress = "0x0000000000000000000000000000000000000000"
        val btcAddr = _state.value.btcAddress.ifEmpty { "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx" }

        viewModelScope.launch {
            try {
                val ethArgs = """{"to":"$zeroPadAddress","value":"1000"}"""
                val ethResult = withWallet {
                    it.callMethod(
                        methodName = "quoteSendTransaction",
                        network = "sepolia",
                        accountIndex = 0,
                        args = ethArgs,
                        timeout = readTimeout
                    )
                }
                val fee = extractFee(ethResult)
                update { copy(quotedFeeEth = fee, feeQuoteErrorEth = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("WDK", "ETH fee quote failed: ${describeForLog(e)}")
                update { copy(feeQuoteErrorEth = errorText(e)) }
            }
        }

        viewModelScope.launch {
            try {
                val btcArgs = """{"to":"$btcAddr","value":"1000","confirmationTarget":1}"""
                val btcResult = withWallet {
                    it.callMethod(
                        methodName = "quoteSendTransaction",
                        network = "bitcoin",
                        accountIndex = 0,
                        args = btcArgs,
                        timeout = readTimeout
                    )
                }
                val fee = extractFee(btcResult)
                update { copy(quotedFeeBtc = fee, feeQuoteErrorBtc = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("WDK", "BTC fee quote failed: ${describeForLog(e)}")
                update { copy(feeQuoteErrorBtc = errorText(e)) }
            }
        }
    }

    private fun extractFee(result: Any): String {
        if (result is JSONObject) {
            val fee = result.opt("fee")
            if (fee != null) return fee.toString()
        }
        return result.toString()
    }

    private fun toSmallestUnit(amount: String, decimals: Int): String? {
        return try {
            val decimal = BigDecimal(amount)
            val multiplier = BigDecimal.TEN.pow(decimals)
            decimal.multiply(multiplier).toBigInteger().toString()
        } catch (e: Exception) { null }
    }

    private fun extractTxHash(result: Any): String {
        if (result is JSONObject) {
            val hash = result.optString("hash", "")
            if (hash.isNotEmpty()) return hash
        }
        val str = result.toString()
        if (str.startsWith("0x")) return str
        return try {
            val json = JSONObject(str)
            json.optString("hash", str)
        } catch (_: Exception) { str }
    }

    fun updateSendNetwork(network: Network) {
        update { copy(sendNetwork = network) }
    }

    fun updateSendAddress(address: String) {
        update { copy(sendAddress = address) }
    }

    fun updateSendAmount(amount: String) {
        update { copy(sendAmount = amount) }
    }

    fun updateReceiveNetwork(network: Network) {
        update { copy(receiveNetwork = network) }
    }

    fun updateSignNetwork(network: Network) {
        update { copy(signNetwork = network) }
    }

    fun updateSignMessage(message: String) {
        update { copy(signMessage = message) }
    }

    fun setSendMax() {
        update { copy(sendAmount = maxSendAmount) }
    }

    fun doSend() {
        val s = _state.value
        val address = s.sendAddress.trim()
        val amount = s.sendAmount.trim()
        if (address.isEmpty() || amount.isEmpty()) {
            showToast("Please fill in address and amount")
            return
        }
        if (!s.isWdkInitialized || wdkCore == null) {
            showToast("Wallet not initialized")
            return
        }

        val decimals = if (s.sendNetwork == Network.ETH) 18 else 8
        val valueInSmallestUnit = toSmallestUnit(amount, decimals) ?: run {
            showToast("Invalid amount")
            return
        }

        if (!isPositiveAmount(valueInSmallestUnit)) {
            showToast("Amount must be greater than 0")
            return
        }

        val balance = if (s.sendNetwork == Network.ETH) s.ethBalance else s.btcBalance
        val quotedFee = if (s.sendNetwork == Network.ETH) s.quotedFeeEth else s.quotedFeeBtc
        val balanceError = when {
            exceedsBalance(valueInSmallestUnit, balance) -> "Amount exceeds available balance"
            exceedsBalance(valueInSmallestUnit, balance, quotedFee) -> "Amount plus network fee exceeds available balance"
            else -> null
        }
        if (balanceError != null) {
            showToast(balanceError)
            fetchBalance()
            return
        }

        val networkRpc = if (s.sendNetwork == Network.ETH) "sepolia" else "bitcoin"
        val tx = PendingTx(network = s.sendNetwork, toAddress = address, amount = amount)
        val txId = tx.id

        val txList = s.pendingTransactions.toMutableList()
        txList.add(tx)
        update { copy(pendingTransactions = txList, sendAddress = "", sendAmount = "") }
        showToast("Transaction submitted", success = true)

        viewModelScope.launch {
            try {
                val argsJson = """{"to":"$address","value":"$valueInSmallestUnit"}"""
                // A send that was in flight when the worklet stopped may have gone out, so it is
                // not made a second time.
                val result = withWallet(repeatAfterStop = false) {
                    it.callMethod(
                        methodName = "sendTransaction",
                        network = networkRpc,
                        accountIndex = 0,
                        args = argsJson,
                        timeout = WorkletDebug.readTimeout ?: SEND_TIMEOUT
                    )
                }
                val hash = extractTxHash(result)
                updateTx(txId, TxStatus.COMPLETED, hash = hash)
                showToast("Transaction broadcast!", success = true)
                fetchBalance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isSendOutcomeUnknown(e)) {
                    updateTx(txId, TxStatus.NOT_CONFIRMED, error = SEND_NOT_CONFIRMED_MESSAGE)
                    showToast("Not confirmed: ${errorText(e)}")
                } else {
                    android.util.Log.w("WDK", "Send failed: ${describeForLog(e)}")
                    updateTx(txId, TxStatus.FAILED, error = errorText(e))
                    showToast("Send failed: ${errorText(e)}")
                }
            }
        }
    }

    private fun updateTx(id: String, status: TxStatus, hash: String? = null, error: String? = null) {
        val txList = _state.value.pendingTransactions.toMutableList()
        val index = txList.indexOfFirst { it.id == id }
        if (index >= 0) {
            txList[index] = txList[index].copy(status = status, hash = hash, error = error)
            update { copy(pendingTransactions = txList) }
        }
    }

    fun clearCompletedTransactions() {
        val txList = _state.value.pendingTransactions.filter { it.status == TxStatus.PENDING }
        update { copy(pendingTransactions = txList) }
    }

    private fun jsonEncodeString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return "\"$escaped\""
    }

    fun doSign() {
        val message = _state.value.signMessage.trim()
        if (message.isEmpty()) return
        if (!_state.value.isWdkInitialized || wdkCore == null) {
            showToast("Wallet not initialized")
            return
        }
        update { copy(verifyResult = null) }

        val network = if (_state.value.signNetwork == Network.ETH) "sepolia" else "bitcoin"
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Signing message...") }
            try {
                val result = withWallet {
                    it.callMethod(
                        methodName = "sign",
                        network = network,
                        accountIndex = 0,
                        args = jsonEncodeString(message),
                        timeout = readTimeout
                    )
                }
                update { copy(signResult = result.toString(), currentScreen = Screen.Sign, isLoading = false, statusText = "") }
                showToast("Message signed successfully", success = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(isLoading = false, statusText = "") }
                showToast("Sign failed: ${errorText(e)}")
            }
        }
    }

    fun doVerify() {
        val signature = _state.value.signResult ?: return
        val message = _state.value.signMessage.trim()
        if (message.isEmpty()) return
        if (!_state.value.isWdkInitialized || wdkCore == null) {
            showToast("Wallet not initialized")
            return
        }

        val network = if (_state.value.signNetwork == Network.ETH) "sepolia" else "bitcoin"
        overlayJob = viewModelScope.launch {
            update { copy(isLoading = true, statusText = "Verifying signature...") }
            try {
                val argsArray = JSONArray().apply {
                    put(message)
                    put(signature)
                }
                val result = withWallet {
                    it.callMethod(
                        methodName = "verify",
                        network = network,
                        accountIndex = 0,
                        args = argsArray.toString(),
                        timeout = readTimeout
                    )
                }
                val valid = isValidVerificationResult(result)
                update { copy(verifyResult = valid, isLoading = false, statusText = "") }
                showToast(if (valid) "Signature is valid" else "Signature is invalid", success = valid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { copy(verifyResult = false, isLoading = false, statusText = "") }
                showToast("Verify failed: ${errorText(e)}")
            }
        }
    }

    fun deleteWallet() {
        overlayJob?.cancel()
        overlayJob = null
        val old = wdkCore
        wdkCore = null
        encryptionKey = ""
        encryptedSeed = ""
        clearCredentials()
        update { WalletUiState() }
        showToast("Wallet deleted")
        // The saved wallet is gone at once, also when the worklet does not answer. Stopping the
        // worklet wipes the seed it holds.
        shutdownScope.launch {
            try { old?.shutdown() } catch (_: Exception) {}
        }
    }

    fun resetImport() {
        update { copy(importWords = List(12) { "" }, importError = false) }
    }

    fun resetSign() {
        update { copy(
            signMessage = "Login to MyDApp\nTimestamp: 1711036800\nNonce: a3f8c2",
            signResult = null,
            verifyResult = null
        ) }
    }

    fun resetSend() {
        update { copy(sendAddress = "", sendAmount = "", sendNetwork = Network.ETH) }
    }

    val formattedEthBalance: String
        get() {
            val wei = _state.value.ethBalance.toDoubleOrNull() ?: return "${_state.value.ethBalance} ETH"
            val eth = wei / 1_000_000_000_000_000_000.0
            return if (eth == 0.0) "0.0000 ETH" else String.format(Locale.US, "%.4f ETH", eth)
        }

    val formattedBtcBalance: String
        get() {
            val satoshis = _state.value.btcBalance.toDoubleOrNull() ?: return "${_state.value.btcBalance} BTC"
            val btc = satoshis / 100_000_000.0
            return if (btc == 0.0) "0.0000 BTC" else String.format(Locale.US, "%.4f BTC", btc)
        }

    val receiveAddress: String
        get() = if (_state.value.receiveNetwork == Network.ETH) _state.value.ethAddress else _state.value.btcAddress

    val receiveLabel: String
        get() = if (_state.value.receiveNetwork == Network.ETH) "Your Ethereum Sepolia address" else "Your Bitcoin Testnet address"

    val sendFee: String
        get() {
            val s = _state.value
            return if (s.sendNetwork == Network.ETH) {
                val feeWei = s.quotedFeeEth?.let { BigDecimal(it) }
                    ?: return if (s.feeQuoteErrorEth != null) "Unavailable" else "Estimating..."
                val gwei = feeWei.divide(BigDecimal("1000000000"))
                "~${gwei.toPlainString()} Gwei"
            } else {
                val feeSats = s.quotedFeeBtc?.let { BigDecimal(it) }
                    ?: return if (s.feeQuoteErrorBtc != null) "Unavailable" else "Estimating..."
                "~${feeSats.toPlainString()} sats"
            }
        }

    /** Why the fee of the selected network could not be quoted, or null. */
    val sendFeeError: String?
        get() = if (_state.value.sendNetwork == Network.ETH) _state.value.feeQuoteErrorEth else _state.value.feeQuoteErrorBtc

    val sendNetworkLabel: String
        get() = if (_state.value.sendNetwork == Network.ETH) "Ethereum Sepolia" else "Bitcoin Testnet"

    val sendTokenLabel: String
        get() = if (_state.value.sendNetwork == Network.ETH) "ETH" else "BTC"

    val maxSendAmount: String
        get() {
            val s = _state.value
            return if (s.sendNetwork == Network.ETH) {
                val balance = BigDecimal(s.ethBalance)
                val fee = s.quotedFeeEth?.let { BigDecimal(it) } ?: return "0"
                val feeWithMargin = fee.multiply(BigDecimal("1.2"))
                val maxWei = balance.subtract(feeWithMargin)
                if (maxWei <= BigDecimal.ZERO) "0"
                else maxWei.divide(BigDecimal("1000000000000000000")).toPlainString()
            } else {
                val balance = BigDecimal(s.btcBalance)
                val fee = s.quotedFeeBtc?.let { BigDecimal(it) } ?: return "0"
                val feeWithMargin = fee.multiply(BigDecimal("1.2"))
                val maxSats = balance.subtract(feeWithMargin)
                if (maxSats <= BigDecimal.ZERO) "0"
                else maxSats.divide(BigDecimal("100000000")).toPlainString()
            }
        }

    override fun onCleared() {
        super.onCleared()
        // shutdown() suspends and viewModelScope is already cancelled here, so the worklet is
        // stopped on a scope that outlives the view model.
        val core = wdkCore ?: return
        shutdownScope.launch {
            try { core.shutdown() } catch (_: Exception) {}
        }
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return WalletViewModel(context.applicationContext) as T
        }
    }
}
