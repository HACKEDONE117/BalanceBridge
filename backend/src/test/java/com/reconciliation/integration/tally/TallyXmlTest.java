package com.reconciliation.integration.tally;

import com.reconciliation.model.Transaction;
import com.reconciliation.normalizer.DescriptionNormalizer;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TallyXmlTest {

    private final TallyXmlBuilder builder = new TallyXmlBuilder();
    private final TallyResponseParser parser = new TallyResponseParser(new DescriptionNormalizer());

    @Test
    void paymentVoucherUsesExactTallySignsAndEscaping() {
        TallyVoucherDraft draft = new TallyVoucherDraft();
        draft.setTransactionId("tx1");
        draft.setDate("2026-04-15");
        draft.setVoucherType("Payment");
        draft.setBankLedgerName("HDFC Bank");
        draft.setCounterpartLedgerName("Ramesh & Sons");
        draft.setAmount(1250.50);
        draft.setBankTransactionType("DEBIT");
        draft.setNarration("NEFT DR-RAMESH & SONS <INV#42>");
        draft.setReferenceNumber("HDFCN520260415123456");

        String xml = builder.buildVoucherImportEnvelope("Acme & Co", List.of(draft));

        assertTrue(xml.contains("<SVCURRENTCOMPANY>Acme &amp; Co</SVCURRENTCOMPANY>"));
        assertTrue(xml.contains("<LEDGERNAME>Ramesh &amp; Sons</LEDGERNAME>"));
        assertTrue(xml.contains("<ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>\n              <AMOUNT>-1250.50</AMOUNT>"));
        assertTrue(xml.contains("<LEDGERNAME>HDFC Bank</LEDGERNAME>"));
        assertTrue(xml.contains("<ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n              <AMOUNT>1250.50</AMOUNT>"));
        assertTrue(xml.contains("<INSTRUMENTNUMBER>HDFCN520260415123456</INSTRUMENTNUMBER>"));
        assertTrue(xml.contains("<DATE>20260415</DATE>"));
        assertTrue(xml.contains("REMOTEID=\"BB-"));
    }

    @Test
    void receiptVoucherUsesExactTallySigns() {
        TallyVoucherDraft draft = new TallyVoucherDraft();
        draft.setTransactionId("tx2");
        draft.setDate("2026-04-16");
        draft.setVoucherType("Receipt");
        draft.setBankLedgerName("HDFC Bank");
        draft.setCounterpartLedgerName("Bank Interest Received");
        draft.setAmount(450.00);
        draft.setBankTransactionType("CREDIT");
        draft.setNarration("INT CR Q1");

        String xml = builder.buildVoucherImportEnvelope("Acme", List.of(draft));

        assertTrue(xml.contains("<LEDGERNAME>Bank Interest Received</LEDGERNAME>\n              <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n              <AMOUNT>450.00</AMOUNT>"));
        assertTrue(xml.contains("<LEDGERNAME>HDFC Bank</LEDGERNAME>\n              <ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>\n              <AMOUNT>-450.00</AMOUNT>"));
    }

    @Test
    void parseCompaniesAndLedgersSortsBankAccountsFirst() throws Exception {
        String compXml = "<ENVELOPE><BODY><DATA><COLLECTION>" +
                "<COMPANY NAME=\"Vijay Traders\"/>" +
                "<COMPANY NAME=\"Apex Corp\"/>" +
                "</COLLECTION></DATA></BODY></ENVELOPE>";
        List<String> companies = parser.parseCompanies(compXml);
        assertEquals(List.of("Vijay Traders", "Apex Corp"), companies);

        String ledgerXml = "<ENVELOPE><BODY><DATA><COLLECTION>" +
                "<LEDGER NAME=\"Office Rent\"><PARENT>Indirect Expenses</PARENT></LEDGER>" +
                "<LEDGER NAME=\"HDFC Bank\"><PARENT>Bank Accounts</PARENT></LEDGER>" +
                "</COLLECTION></DATA></BODY></ENVELOPE>";
        List<TallyLedgerInfo> ledgers = parser.parseLedgers(ledgerXml);
        assertEquals(2, ledgers.size());
        assertEquals("HDFC Bank", ledgers.get(0).getName());
        assertTrue(ledgers.get(0).isBankAccount());
    }

    @Test
    void parseBankVouchersMapsDebitCreditAndFiltersByLedgerAndDate() throws Exception {
        String voucherXml = """
                <ENVELOPE><BODY><DATA><COLLECTION>
                  <VOUCHER>
                    <DATE>20260410</DATE>
                    <VOUCHERTYPENAME>Payment</VOUCHERTYPENAME>
                    <VOUCHERNUMBER>12</VOUCHERNUMBER>
                    <NARRATION>Paid via NEFT UTR1234567890</NARRATION>
                    <GUID>guid-abc-1</GUID>
                    <ALLLEDGERENTRIES.LIST>
                      <LEDGERNAME>Amber Industries</LEDGERNAME>
                      <ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>
                      <AMOUNT>-5000.00</AMOUNT>
                    </ALLLEDGERENTRIES.LIST>
                    <ALLLEDGERENTRIES.LIST>
                      <LEDGERNAME>HDFC Bank</LEDGERNAME>
                      <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>
                      <AMOUNT>5000.00</AMOUNT>
                      <BANKALLOCATIONS.LIST>
                        <INSTRUMENTNUMBER>UTR1234567890</INSTRUMENTNUMBER>
                      </BANKALLOCATIONS.LIST>
                    </ALLLEDGERENTRIES.LIST>
                  </VOUCHER>
                  <VOUCHER>
                    <DATE>20260301</DATE>
                    <VOUCHERTYPENAME>Receipt</VOUCHERTYPENAME>
                    <ALLLEDGERENTRIES.LIST>
                      <LEDGERNAME>HDFC Bank</LEDGERNAME>
                      <ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>
                      <AMOUNT>-999.00</AMOUNT>
                    </ALLLEDGERENTRIES.LIST>
                  </VOUCHER>
                </COLLECTION></DATA></BODY></ENVELOPE>
                """;

        List<Transaction> txns = parser.parseBankVouchers(
                voucherXml, "recon1", "HDFC Bank",
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30));

        assertEquals(1, txns.size());
        Transaction tx = txns.get(0);
        assertEquals("ACCOUNTING", tx.getSource());
        assertEquals("DEBIT", tx.getTransactionType());
        assertEquals(5000.0, tx.getAmount());
        assertEquals(5000.0, tx.getDebit());
        assertEquals("UTR1234567890", tx.getReferenceNumber());
        assertEquals("guid-abc-1", tx.getExternalRefId());
        assertTrue(tx.getDescription().contains("Amber Industries"));
    }

    @Test
    void parseImportResultHandlesSuccessAndLineError() {
        TallyResponseParser.ImportResult ok = parser.parseImportResult(
                "<RESPONSE><CREATED>1</CREATED><ALTERED>0</ALTERED><ERRORS>0</ERRORS></RESPONSE>");
        assertTrue(ok.isSuccess());
        assertEquals(1, ok.getCreated());

        TallyResponseParser.ImportResult fail = parser.parseImportResult(
                "<RESPONSE><CREATED>0</CREATED><ERRORS>1</ERRORS><LINEERROR>Ledger 'Foo' does not exist!</LINEERROR></RESPONSE>");
        assertFalse(fail.isSuccess());
        assertTrue(fail.getLineError().contains("Foo"));
    }
}
