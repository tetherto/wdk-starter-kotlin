package to.tether.wdk.starter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import to.tether.wdk.core.WdkError

class WalletViewModelTest {
    @Test
    fun acceptsPrimitiveBooleanResults() {
        assertTrue(isValidVerificationResult(true))
        assertFalse(isValidVerificationResult(false))
    }

    @Test
    fun rejectsStringAndStructuredResults() {
        assertFalse(isValidVerificationResult("true"))
        assertFalse(isValidVerificationResult("1"))
        assertFalse(isValidVerificationResult(mapOf("valid" to true)))
    }

    @Test
    fun treatsSeedDecryptionFailureAsUnusableCredentials() {
        // Arrange:
        val error = WdkError.Worklet(WdkError.Code.DECRYPTION_FAILED, "Error", "Failed to decrypt seed: Decryption failed")

        // Act:
        val unusable = isUnusableCredentialsError(error)

        // Assert:
        assertTrue(unusable)
    }

    @Test
    fun keepsCredentialsOnOtherWorkletErrors() {
        // Arrange:
        val sameCodeOtherCause = WdkError.Worklet(WdkError.Code.BAD_REQUEST, "Error", "encryptedSeed must be a base64 string")
        val initFailure = WdkError.Worklet(WdkError.Code.WDK_MANAGER_INIT, "Error", "Failed to load WDK")
        val transportFailure = WdkError.WorkletStopped("WORKER_EXITED", "Worklet exited", exitCode = 1)

        // Act:
        val results = listOf(sameCodeOtherCause, initFailure, transportFailure).map { isUnusableCredentialsError(it) }

        // Assert:
        assertFalse(results[0])
        assertFalse(results[1])
        assertFalse(results[2])
    }

    @Test
    fun keepsCredentialsOnErrorsThatDoNotComeFromTheWorklet() {
        // Arrange:
        val error = IllegalStateException("Failed to decrypt seed")

        // Act:
        val unusable = isUnusableCredentialsError(error)

        // Assert:
        assertFalse(unusable)
    }

    @Test
    fun opensTheWalletAgainWhenTheWorkletStoppedOrHasNoWallet() {
        // Arrange:
        val stopped = WdkError.WorkletStopped("WORKER_KILLED", "Worklet killed")
        val sessionClosed = WdkError.WorkletStopped(null, "Connection closed")
        val noWallet = WdkError.Worklet(WdkError.Code.WDK_MANAGER_INIT, "Error", "WDK not initialized")

        // Act:
        val results = listOf(stopped, sessionClosed, noWallet).map { isWalletLostError(it) }

        // Assert:
        assertTrue(results[0])
        assertTrue(results[1])
        assertTrue(results[2])
    }

    @Test
    fun doesNotOpenTheWalletAgainOnOtherErrors() {
        // Arrange:
        val walletError = WdkError.Worklet(WdkError.Code.WALLET_ERROR, "Error", "insufficient funds")
        val badResponse = WdkError.InvalidResponse("not JSON")
        val notFromTheCore = IllegalStateException("WDK_MANAGER_INIT")

        // Act:
        val results = listOf(walletError, badResponse, notFromTheCore).map { isWalletLostError(it) }

        // Assert:
        assertFalse(results[0])
        assertFalse(results[1])
        assertFalse(results[2])
    }

    @Test
    fun treatsASendWithNoAnswerAsNotConfirmed() {
        // Arrange:
        val deadlinePassed = WdkError.Timeout()
        val workletDied = WdkError.WorkletStopped("WORKER_KILLED", "Worklet killed")
        val rejected = WdkError.Worklet(WdkError.Code.WALLET_ERROR, "Error", "insufficient funds")

        // Act:
        val results = listOf(deadlinePassed, workletDied, rejected).map { isSendOutcomeUnknown(it) }

        // Assert:
        assertTrue(results[0])
        assertTrue(results[1])
        assertFalse(results[2])
    }

    @Test
    fun showsAPassedDeadlineAsTimedOut() {
        // Arrange:
        val deadlinePassed = WdkError.Timeout()
        val rejected = WdkError.Worklet(WdkError.Code.WALLET_ERROR, "Error", "insufficient funds")

        // Act:
        val texts = listOf(deadlinePassed, rejected).map { errorText(it) }

        // Assert:
        assertEquals("timed out", texts[0])
        assertEquals("insufficient funds", texts[1])
    }

    @Test
    fun showsTheNameAndReasonOfAWorkletError() {
        // Arrange:
        val withReason = WdkError.Worklet(
            code = WdkError.Code.WALLET_ERROR,
            name = "TransactionError",
            message = "Not enough funds",
            details = mapOf("reason" to WdkError.Detail.Text("INSUFFICIENT_BALANCE"))
        )
        val withName = WdkError.Worklet(WdkError.Code.WALLET_ERROR, "ProviderRequiredError", "No provider")
        val plain = WdkError.Worklet(WdkError.Code.BAD_REQUEST, "Error", "Invalid mnemonic")

        // Act:
        val texts = listOf(withReason, withName, plain).map { errorText(it) }

        // Assert:
        assertEquals("TransactionError (INSUFFICIENT_BALANCE): Not enough funds", texts[0])
        assertEquals("ProviderRequiredError: No provider", texts[1])
        assertEquals("Invalid mnemonic", texts[2])
    }

    @Test
    fun detectsAmountAboveBalanceWithoutLosingPrecision() {
        // Arrange:
        val balanceInWei = "137800000000000000"
        val oneWeiMore = "137800000000000001"

        // Act:
        val exceeds = exceedsBalance(amount = oneWeiMore, balance = balanceInWei)

        // Assert:
        assertTrue(exceeds)
    }

    @Test
    fun allowsAmountUpToTheFullBalance() {
        // Arrange:
        val balanceInSatoshis = "450000"

        // Act:
        val fullBalance = exceedsBalance(amount = "450000", balance = balanceInSatoshis)
        val partOfBalance = exceedsBalance(amount = "1000", balance = balanceInSatoshis)

        // Assert:
        assertFalse(fullBalance)
        assertFalse(partOfBalance)
    }

    @Test
    fun rejectsZeroAndNegativeAmounts() {
        // Arrange:
        val zero = "0"
        val negative = "-1"

        // Act:
        val zeroIsPositive = isPositiveAmount(zero)
        val negativeIsPositive = isPositiveAmount(negative)

        // Assert:
        assertFalse(zeroIsPositive)
        assertFalse(negativeIsPositive)
    }

    @Test
    fun acceptsTheSmallestUnitAsAnAmount() {
        // Arrange:
        val oneSatoshi = "1"

        // Act:
        val positive = isPositiveAmount(oneSatoshi)

        // Assert:
        assertTrue(positive)
    }

    @Test
    fun countsTheQuotedFeeAgainstTheBalance() {
        // Arrange:
        val balanceInWei = "137800000000000000"
        val feeInWei = "294000"
        val balanceMinusFee = "137799999999706000"
        val oneWeiTooMuch = "137799999999706001"

        // Act:
        val affordable = exceedsBalance(amount = balanceMinusFee, balance = balanceInWei, fee = feeInWei)
        val tooMuch = exceedsBalance(amount = oneWeiTooMuch, balance = balanceInWei, fee = feeInWei)

        // Assert:
        assertFalse(affordable)
        assertTrue(tooMuch)
    }

    @Test
    fun comparesTheAmountAloneWhenNoFeeIsQuoted() {
        // Arrange:
        val balanceInSatoshis = "450000"

        // Act:
        val exceeds = exceedsBalance(amount = "450000", balance = balanceInSatoshis, fee = null)

        // Assert:
        assertFalse(exceeds)
    }
}
