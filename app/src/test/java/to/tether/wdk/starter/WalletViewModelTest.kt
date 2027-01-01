package to.tether.wdk.starter

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val error = WdkError.RpcError("BAD_REQUEST", "Failed to decrypt seed: Decryption failed")

        // Act:
        val unusable = isUnusableCredentialsError(error)

        // Assert:
        assertTrue(unusable)
    }

    @Test
    fun keepsCredentialsOnOtherWorkletErrors() {
        // Arrange:
        val sameCodeOtherCause = WdkError.RpcError("BAD_REQUEST", "Invalid networks configuration")
        val initFailure = WdkError.RpcError("WDK_MANAGER_INIT", "Failed to load WDK")
        val transportFailure = WdkError.IpcError("Worklet closed")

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

    @Test
    fun readsTwelvePastedWordsInLowercase() {
        // Arrange:
        val words = List(12) { "word$it" }
        val pasted = "  " + words.joinToString(" \n").uppercase() + "\n"

        // Act:
        val parsed = parseSeedPhrase(pasted)

        // Assert:
        assertEquals(words, parsed)
    }

    @Test
    fun rejectsPastedPhrasesThatDoNotHaveTwelveWords() {
        // Arrange:
        val wordCounts = listOf(0, 1, 11, 13, 24)

        // Act:
        val parsed = wordCounts.map { count -> parseSeedPhrase(List(count) { "word$it" }.joinToString(" ")) }

        // Assert:
        parsed.forEach { assertNull(it) }
    }

    @Test
    fun keepsQuotesInAnAddressInsideTheAddressField() {
        // Arrange:
        val address = "0x1\",\"value\":\"999\",\"data\":\"0xff"

        // Act:
        val args = JSONObject(transactionArgs(to = address, value = "1000"))

        // Assert:
        assertEquals(setOf("to", "value"), args.keySet())
        assertEquals(address, args.getString("to"))
        assertEquals("1000", args.getString("value"))
    }

    @Test
    fun addsTheConfirmationTargetAsANumber() {
        // Arrange:
        val target = 1

        // Act:
        val args = JSONObject(transactionArgs(to = "tb1q", value = "1000", confirmationTarget = target))

        // Assert:
        assertEquals(target, args.get("confirmationTarget"))
        assertEquals("1000", args.get("value"))
    }

    @Test
    fun acceptsAddressesOfTheSelectedNetwork() {
        // Arrange:
        val ethAddress = "0x52908400098527886E0F7030069857D2E4169EE7"
        val btcAddresses = listOf(
            "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx",
            "TB1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KXPJZSX",
            "tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sl5k7",
            "mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn",
            "2MzQwSSnBHWHqSAqtTVQ6v47XtaisrJa1Vc",
        )

        // Act:
        val eth = hasAddressFormat(ethAddress, Network.ETH)
        val btc = btcAddresses.map { hasAddressFormat(it, Network.BTC) }

        // Assert:
        assertTrue(eth)
        btc.forEach { assertTrue(it) }
    }

    @Test
    fun rejectsOtherTextAndAddressesOfOtherNetworks() {
        // Arrange:
        val ethAddress = "0x52908400098527886E0F7030069857D2E4169EE7"
        val btcAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
        val notEth = listOf("", btcAddress, ethAddress.dropLast(1), ethAddress + "0", "$ethAddress\",\"value\":\"1")
        val notBtc = listOf(
            "",
            ethAddress,
            "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
            "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa",
            "Tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx",
            "$btcAddress\",\"value\":\"1",
        )

        // Act:
        val eth = notEth.map { hasAddressFormat(it, Network.ETH) }
        val btc = notBtc.map { hasAddressFormat(it, Network.BTC) }

        // Assert:
        eth.forEach { assertFalse(it) }
        btc.forEach { assertFalse(it) }
    }
}
