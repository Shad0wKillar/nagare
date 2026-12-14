package pk.nagare.core.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.model.TransactionType

class PakistaniSmsParserTest {

    private val t0 = 1_765_700_000_000L

    @Test
    fun parsesRealMeezanBank8079Templates() {
        // 1. Internet purchase
        val res1 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8079",
                body = "PKR 5,600.00 charged at OPENAI CHATGPT as internet purchase, from A/C xxx1475 (BRANCH LHR) on 07-Nov-26 at 10:13",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(ProviderCode.MEEZAN, res1.transaction.provider)
        assertEquals(TransactionType.OUTFLOW, res1.transaction.type)
        assertEquals(560_000L, res1.transaction.amountPaisa)
        assertEquals("OPENAI CHATGPT", res1.transaction.merchantOrCounterparty)
        assertEquals("1475", res1.transaction.accountHintLast4)
        assertEquals("cat_mobile", res1.transaction.suggestedCategoryId)

        // 2. Reversal inflow
        val res2 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8079",
                body = "PKR 1,250.50 is reversed into your A/C xxx1475 of BRANCH LHR on 02-Oct-26 at 05:36 TID:99887766",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.INFLOW, res2.transaction.type)
        assertEquals(125_050L, res2.transaction.amountPaisa)
        assertEquals("99887766", res2.transaction.externalRefId)

        // 3. Raast received
        val res3 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8079",
                body = "PKR 15,000 received from A.KHAN AC# xxxPYMT PK63NAYA12345 as RAAST payment to your AC# 1475 of BRANCH LHR on 10-Dec-26 at 14:20",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.INFLOW, res3.transaction.type)
        assertEquals(1_500_000L, res3.transaction.amountPaisa)
        assertEquals("A.KHAN", res3.transaction.merchantOrCounterparty)

        // 4. IBFT sent with Fee & TID
        val res4 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8079",
                body = "PKR 8,500 sent to BILAL AHMED JAZZCASH-xxx3590 from A/C xxx1475 of BRANCH LHR on 11-Dec-26 at 09:15 Fee: Rs. 23.44 TID:44556677",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.OUTFLOW, res4.transaction.type)
        assertEquals(850_000L, res4.transaction.amountPaisa)
        assertEquals(2_344L, res4.transaction.feePaisa)
        assertEquals("44556677", res4.transaction.externalRefId)
        assertEquals("BILAL AHMED", res4.transaction.merchantOrCounterparty)

        // 5. Generic Meezan debit
        val res5 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8079",
                body = "PKR 2,000 has been debited at 18:10 on 10-Dec-26 TID:123456, If you have not done this transaction, please inform us at 111331331",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.OUTFLOW, res5.transaction.type)
        assertEquals(200_000L, res5.transaction.amountPaisa)
        assertEquals("123456", res5.transaction.externalRefId)
    }

    @Test
    fun parsesRealJazzCash8558Templates() {
        // 1. JazzCash IBFT sent with fee + TID
        val res1 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8558",
                body = "Rs 3,450 sent to USMAN TARIQ, A/C: 03001234567 on 13/12/2026 at 14:19:56. Fee: Rs 10.50, TID:998877665544 via IBFT",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(ProviderCode.JAZZCASH, res1.transaction.provider)
        assertEquals(TransactionType.OUTFLOW, res1.transaction.type)
        assertEquals(345_000L, res1.transaction.amountPaisa)
        assertEquals(1_050L, res1.transaction.feePaisa)
        assertEquals("USMAN TARIQ", res1.transaction.merchantOrCounterparty)
        assertEquals("998877665544", res1.transaction.externalRefId)

        // 2. JazzCash received
        val res2 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8558",
                body = "Rs 12,000 received from ALI ZAHID, A/C: *******1234 on 12/12/2026 at 13:42:58. TID:776655443322 via JazzCash",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.INFLOW, res2.transaction.type)
        assertEquals(1_200_000L, res2.transaction.amountPaisa)
        assertEquals("ALI ZAHID", res2.transaction.merchantOrCounterparty)
        assertEquals("776655443322", res2.transaction.externalRefId)

        // 3. Verbose JazzCash RAAST sent
        val res3 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8558",
                body = "Dear TEST USER, an amount of Rs. 4,500.00 has been successfully sent to AHSAN AHMAD of IBAN No: ****8901 on 2026-09-26 at 16:40:12. TID:1122334455 via RAAST",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.OUTFLOW, res3.transaction.type)
        assertEquals(450_000L, res3.transaction.amountPaisa)
        assertEquals("AHSAN AHMAD", res3.transaction.merchantOrCounterparty)
        assertEquals("1122334455", res3.transaction.externalRefId)

        // 4. Urdu script & Urdu digits
        val res4 = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "8558",
                body = "آپ کے اکاؤنٹ میں Rs. ۲,۵۰۰ موصول ہو گئے ہیں۔ TID:55667788",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.INFLOW, res4.transaction.type)
        assertEquals(250_000L, res4.transaction.amountPaisa)
    }

    @Test
    fun parsesAtmFintechEasyPaisaAndForeignSpend() {
        // ATM withdrawal -> TRANSFER + isAtmOrCashOut
        val atm = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "HBL",
                body = "PKR 10,000.00 withdrawn at ATM Gulberg from A/C XXXX4821. Fee: Rs. 23.44. Avl Bal: PKR 42,310.50. Ref: 889900",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(TransactionType.TRANSFER, atm.transaction.type)
        assertTrue(atm.transaction.isAtmOrCashOut)
        assertEquals(1_000_000L, atm.transaction.amountPaisa)
        assertEquals(2_344L, atm.transaction.feePaisa)
        assertEquals(4_231_050L, atm.transaction.reportedBalancePaisa)

        // SadaPay Push Notification
        val sada = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "SadaPay",
                body = "Card spend | You spent Rs. 1,450 at Foodpanda using your SadaPay card ending 4411. Remaining balance: Rs. 9,200.00",
                receivedAtEpochMs = t0,
                source = CaptureSource.NOTIFICATION,
                packageName = "com.sadapay.app",
            ),
        ) as SmsParseResult.Matched
        assertEquals(ProviderCode.SADAPAY, sada.transaction.provider)
        assertEquals(TransactionType.OUTFLOW, sada.transaction.type)
        assertEquals(145_000L, sada.transaction.amountPaisa)
        assertEquals(920_000L, sada.transaction.reportedBalancePaisa)
        assertEquals("cat_food", sada.transaction.suggestedCategoryId)

        // EasyPaisa Bill Pay
        val ep = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "3737",
                body = "Bill payment of Rs. 3,420.50 to LESCO successful. New Balance: Rs. 6,500.00. TID: 55443322",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(ProviderCode.EASYPAISA, ep.transaction.provider)
        assertEquals(342_050L, ep.transaction.amountPaisa)
        assertEquals("cat_bills", ep.transaction.suggestedCategoryId)

        // Foreign currency + PKR equivalent
        val scb = PakistaniSmsParser.parse(
            RawSmsInput(
                sender = "SCB",
                body = "Your card ending 9012 was charged USD 10.00 / PKR 2,785.00 at NETFLIX on 12-Dec-26. Avl Bal: PKR 55,000.00",
                receivedAtEpochMs = t0,
            ),
        ) as SmsParseResult.Matched
        assertEquals(278_500L, scb.transaction.amountPaisa)
        assertEquals("USD", scb.transaction.foreignCurrency)
        assertEquals("10.00", scb.transaction.foreignAmountText)
    }

    @Test
    fun strictlyRejectsOtpsPromosNoticesAndDeclinedAlerts() {
        val noisySamples = listOf(
            "8558" to "<#> Jazzcash: Warning! Do not share your new device registration OTP with anyone. Your OTP is 8RHED9NHfs",
            "8558" to "Rs. 50,000 tak ka loan hasil karein! Aasani se cash loan ke liye JazzCash App use karein ya *786*4# dial karein!",
            "8558" to "Mubarak ho! Ab Aap ReadyCash se Rs. 25,000 tak ka cash hasil ker saktay hain.",
            "8558" to "Dear User, MPIN entered is not correct. Please dial *786*6*1*2#",
            "8079" to "Dear Customer, to ensure quicker delivery of your digital transaction alerts, we will now be sending them via Mobile App Notifications instead of SMS.",
            "8079" to "As notified earlier, ATM transaction charges will be revised from 01-Jan-27.",
            "99960" to "Dear Customer, your Pak Suzuki Payment of PKR 18,500 is due. Please pay against Consumer ID 123456789 via Haball.",
            "8156" to "[StormFiber] Experience more speed! Sign-up to 25Mbps at Rs. 3,200/month.",
            "HBL" to "Your transaction of PKR 5,000 was declined due to insufficient balance.",
            "HBL" to "Your available balance is PKR 45,000.00.",
            "JAZZ OFFER" to "Monthly Video & Social! 15GB Data @ Rs. 450 balance (Load Rs. 500).",
        )
        for ((sender, body) in noisySamples) {
            val res = PakistaniSmsParser.parse(RawSmsInput(sender, body, t0))
            assertTrue("Expected rejection for [$sender] $body, got $res", res is SmsParseResult.Rejected)
        }
    }

    @Test
    fun supportsUserCustomRulesAndTrailingPeriodRobustness() {
        val custom = CustomRuleSpec(
            id = "my_custom_1",
            name = "Custom Wallet",
            providerCode = ProviderCode.GENERIC_BANK.name,
            senderPattern = "MYWALLET",
            bodyRegex = """Paid (?<amount>[\d,.]+) to (?<merchant>[A-Za-z ]+)""",
            transactionType = TransactionType.OUTFLOW,
            defaultCategoryId = "cat_food",
        )
        val res = PakistaniSmsParser.parse(
            RawSmsInput("MYWALLET", "Paid 650.00 to Chai Wala.", t0),
            customRules = listOf(custom),
        ) as SmsParseResult.Matched
        assertEquals("custom:my_custom_1", res.transaction.ruleId)
        assertEquals(65_000L, res.transaction.amountPaisa)
        assertEquals("Chai Wala", res.transaction.merchantOrCounterparty)

        // Trailing period robustness ("Rs. 500.")
        assertEquals(50_000L, SmsNormalizer.extractFirstAmountPaisa(SmsNormalizer.normalize("Amount Rs. 500.")))
    }

    @Test
    fun handlesReviewEdgeCasesSouthAsianUrduSeparatorsFalseRejectionsAndTid() {
        // South Asian comma grouping: PKR 1,45,000 must parse as 14,500,000 paisa, NOT Rs. 1!
        val southAsian = PakistaniSmsParser.parse(
            RawSmsInput("HBL", "A/C XXXX1234 credited with PKR 1,45,000. Fee: PKR 10.00.", t0),
        ) as SmsParseResult.Matched
        assertEquals(14_500_000L, southAsian.transaction.amountPaisa)
        assertEquals(1_000L, southAsian.transaction.feePaisa)

        // Urdu thousands separator U+066C: PKR ۱٬۲۰۰ must parse as Rs. 1,200!
        val urduSep = PakistaniSmsParser.parse(
            RawSmsInput("8558", "آپ کے اکاؤنٹ میں PKR ۱٬۲۰۰ موصول ہو گئے", t0),
        ) as SmsParseResult.Matched
        assertEquals(120_000L, urduSep.transaction.amountPaisa)

        // "Salary bonus credited" and "Discount Mart" must NOT be rejected by promo filter!
        val bonus = PakistaniSmsParser.parse(
            RawSmsInput("HBL", "Salary bonus PKR 25,000 credited to your A/C XXXX1234.", t0),
        ) as SmsParseResult.Matched
        assertEquals(2_500_000L, bonus.transaction.amountPaisa)

        val discMart = PakistaniSmsParser.parse(
            RawSmsInput("8079", "PKR 2,400 charged at Discount Mart as POS purchase, from A/C xxx1475 on 14-Dec-26", t0),
        ) as SmsParseResult.Matched
        assertEquals(240_000L, discMart.transaction.amountPaisa)

        // Word-bounded sender resolution: "PUBLIC" must NOT match UBL; "Ref Number" must NOT be captured as TID!
        assertEquals(null, PakistaniSmsParser.resolveProvider("PUBLIC", null, "hello"))
        val noFalseTid = PakistaniSmsParser.parse(
            RawSmsInput("HBL", "PKR 500.00 debited from A/C XXXX1234. Ref Number unavailable.", t0),
        ) as SmsParseResult.Matched
        assertEquals(null, noFalseTid.transaction.externalRefId)
    }
}
