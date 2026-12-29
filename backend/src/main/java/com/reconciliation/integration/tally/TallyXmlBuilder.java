package com.reconciliation.integration.tally;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import java.util.Locale;

@Component
public class TallyXmlBuilder {

    private static final DateTimeFormatter TALLY_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final List<DateTimeFormatter> INPUT_DATE_FMTS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("yyyyMMdd"),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yy").toFormatter(Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd-MM-yy"),
            DateTimeFormatter.ofPattern("dd/MM/yy")
    );

    public String buildListCompaniesRequest() {
        return """
                <ENVELOPE>
                  <HEADER>
                    <VERSION>1</VERSION>
                    <TALLYREQUEST>Export</TALLYREQUEST>
                    <TYPE>Collection</TYPE>
                    <ID>BBCompanies</ID>
                  </HEADER>
                  <BODY>
                    <DESC>
                      <STATICVARIABLES>
                        <SVEXPORTFORMAT>$$SysName:XML</SVEXPORTFORMAT>
                      </STATICVARIABLES>
                      <TDL>
                        <TDLMESSAGE>
                          <COLLECTION NAME="BBCompanies" ISINITIALIZE="Yes">
                            <TYPE>Company</TYPE>
                            <FETCH>NAME</FETCH>
                          </COLLECTION>
                        </TDLMESSAGE>
                      </TDL>
                    </DESC>
                  </BODY>
                </ENVELOPE>
                """;
    }

    public String buildListLedgersRequest(String companyName) {
        String companyBlock = (companyName != null && !companyName.trim().isEmpty())
                ? "<SVCURRENTCOMPANY>" + escapeXml(companyName.trim()) + "</SVCURRENTCOMPANY>"
                : "";

        return "<ENVELOPE>\n" +
                "  <HEADER>\n" +
                "    <VERSION>1</VERSION>\n" +
                "    <TALLYREQUEST>Export</TALLYREQUEST>\n" +
                "    <TYPE>Collection</TYPE>\n" +
                "    <ID>BBLedgers</ID>\n" +
                "  </HEADER>\n" +
                "  <BODY>\n" +
                "    <DESC>\n" +
                "      <STATICVARIABLES>\n" +
                "        <SVEXPORTFORMAT>$$SysName:XML</SVEXPORTFORMAT>\n" +
                "        " + companyBlock + "\n" +
                "      </STATICVARIABLES>\n" +
                "      <TDL>\n" +
                "        <TDLMESSAGE>\n" +
                "          <COLLECTION NAME=\"BBLedgers\" ISINITIALIZE=\"Yes\">\n" +
                "            <TYPE>Ledger</TYPE>\n" +
                "            <FETCH>NAME,PARENT</FETCH>\n" +
                "          </COLLECTION>\n" +
                "        </TDLMESSAGE>\n" +
                "      </TDL>\n" +
                "    </DESC>\n" +
                "  </BODY>\n" +
                "</ENVELOPE>";
    }

    public String buildPullBankVouchersRequest(String companyName, LocalDate fromDate, LocalDate toDate) {
        String companyBlock = (companyName != null && !companyName.trim().isEmpty())
                ? "<SVCURRENTCOMPANY>" + escapeXml(companyName.trim()) + "</SVCURRENTCOMPANY>"
                : "";
        String fromStr = fromDate.format(TALLY_DATE_FMT);
        String toStr = toDate.format(TALLY_DATE_FMT);

        return "<ENVELOPE>\n" +
                "  <HEADER>\n" +
                "    <VERSION>1</VERSION>\n" +
                "    <TALLYREQUEST>Export</TALLYREQUEST>\n" +
                "    <TYPE>Collection</TYPE>\n" +
                "    <ID>BBBankVouchers</ID>\n" +
                "  </HEADER>\n" +
                "  <BODY>\n" +
                "    <DESC>\n" +
                "      <STATICVARIABLES>\n" +
                "        <SVEXPORTFORMAT>$$SysName:XML</SVEXPORTFORMAT>\n" +
                "        <SVFROMDATE>" + fromStr + "</SVFROMDATE>\n" +
                "        <SVTODATE>" + toStr + "</SVTODATE>\n" +
                "        " + companyBlock + "\n" +
                "      </STATICVARIABLES>\n" +
                "      <TDL>\n" +
                "        <TDLMESSAGE>\n" +
                "          <COLLECTION NAME=\"BBBankVouchers\" ISINITIALIZE=\"Yes\">\n" +
                "            <TYPE>Voucher</TYPE>\n" +
                "            <FETCH>DATE,VOUCHERTYPENAME,VOUCHERNUMBER,NARRATION,PARTYLEDGERNAME,GUID,MASTERID,ALLLEDGERENTRIES.LIST,BANKALLOCATIONS.LIST</FETCH>\n" +
                "          </COLLECTION>\n" +
                "        </TDLMESSAGE>\n" +
                "      </TDL>\n" +
                "    </DESC>\n" +
                "  </BODY>\n" +
                "</ENVELOPE>";
    }

    public String buildVoucherImportEnvelope(String companyName, List<TallyVoucherDraft> drafts) {
        StringBuilder sb = new StringBuilder();
        sb.append("<ENVELOPE>\n");
        sb.append("  <HEADER>\n");
        sb.append("    <VERSION>1</VERSION>\n");
        sb.append("    <TALLYREQUEST>Import</TALLYREQUEST>\n");
        sb.append("    <TYPE>Data</TYPE>\n");
        sb.append("    <ID>Vouchers</ID>\n");
        sb.append("  </HEADER>\n");
        sb.append("  <BODY>\n");
        sb.append("    <DESC>\n");
        sb.append("      <STATICVARIABLES>\n");
        if (companyName != null && !companyName.trim().isEmpty()) {
            sb.append("        <SVCURRENTCOMPANY>").append(escapeXml(companyName.trim())).append("</SVCURRENTCOMPANY>\n");
        }
        sb.append("      </STATICVARIABLES>\n");
        sb.append("    </DESC>\n");
        sb.append("    <DATA>\n");

        for (TallyVoucherDraft draft : drafts) {
            sb.append(buildSingleVoucherMessage(draft));
        }

        sb.append("    </DATA>\n");
        sb.append("  </BODY>\n");
        sb.append("</ENVELOPE>");
        return sb.toString();
    }

    private String buildSingleVoucherMessage(TallyVoucherDraft draft) {
        double absAmount = Math.abs(draft.getAmount() != null ? draft.getAmount() : 0.0);
        String amtStr = String.format(Locale.US, "%.2f", absAmount);
        String tallyDate = formatDateForTally(draft.getDate());
        String voucherType = normalizeVoucherType(draft.getVoucherType(), draft.getBankTransactionType());
        String remoteId = (draft.getRemoteId() != null && !draft.getRemoteId().isEmpty())
                ? draft.getRemoteId()
                : generateRemoteId(draft.getTransactionId(), draft.getDate(), amtStr, draft.getReferenceNumber(), draft.getNarration());

        // TallyPrime XML Sign Convention:
        //   Debit  -> ISDEEMEDPOSITIVE = Yes, AMOUNT = -absAmount
        //   Credit -> ISDEEMEDPOSITIVE = No,  AMOUNT = +absAmount
        // Bank DEBIT (withdrawal / money OUT) -> Bank Ledger is CREDITED (+amount), Counterpart is DEBITED (-amount)
        // Bank CREDIT (deposit / money IN)    -> Bank Ledger is DEBITED (-amount),  Counterpart is CREDITED (+amount)
        boolean isBankOutflow = "DEBIT".equalsIgnoreCase(draft.getBankTransactionType());

        String bankDeemedPositive = isBankOutflow ? "No" : "Yes";
        String bankAmount = isBankOutflow ? amtStr : "-" + amtStr;

        String counterDeemedPositive = isBankOutflow ? "Yes" : "No";
        String counterAmount = isBankOutflow ? "-" + amtStr : amtStr;

        String bankLedger = escapeXml(safe(draft.getBankLedgerName()));
        String counterLedger = escapeXml(safe(draft.getCounterpartLedgerName()));
        String narration = escapeXml(safe(draft.getNarration()));
        String instNum = draft.getChequeNumber() != null && !draft.getChequeNumber().isBlank()
                ? draft.getChequeNumber().trim()
                : safe(draft.getReferenceNumber()).trim();
        String txnMode = normalizePaymentMode(draft.getPaymentMode(), draft.getNarration(), draft.getChequeNumber());

        StringBuilder v = new StringBuilder();
        v.append("        <TALLYMESSAGE xmlns:UDF=\"TallyUDF\">\n");
        v.append("          <VOUCHER REMOTEID=\"").append(escapeXml(remoteId))
                .append("\" VCHTYPE=\"").append(escapeXml(voucherType))
                .append("\" ACTION=\"Create\" OBJVIEW=\"Accounting Voucher View\">\n");
        v.append("            <DATE>").append(tallyDate).append("</DATE>\n");
        v.append("            <EFFECTIVEDATE>").append(tallyDate).append("</EFFECTIVEDATE>\n");
        v.append("            <VOUCHERTYPENAME>").append(escapeXml(voucherType)).append("</VOUCHERTYPENAME>\n");
        v.append("            <PARTYLEDGERNAME>").append(counterLedger).append("</PARTYLEDGERNAME>\n");
        v.append("            <PERSISTENTVIEW>Accounting Voucher View</PERSISTENTVIEW>\n");
        v.append("            <ISINVOICE>No</ISINVOICE>\n");
        v.append("            <NARRATION>").append(narration).append("</NARRATION>\n");

        // Counterpart Ledger Entry
        v.append("            <ALLLEDGERENTRIES.LIST>\n");
        v.append("              <LEDGERNAME>").append(counterLedger).append("</LEDGERNAME>\n");
        v.append("              <ISDEEMEDPOSITIVE>").append(counterDeemedPositive).append("</ISDEEMEDPOSITIVE>\n");
        v.append("              <AMOUNT>").append(counterAmount).append("</AMOUNT>\n");
        v.append("            </ALLLEDGERENTRIES.LIST>\n");

        // Bank Ledger Entry + Bank Allocation
        v.append("            <ALLLEDGERENTRIES.LIST>\n");
        v.append("              <LEDGERNAME>").append(bankLedger).append("</LEDGERNAME>\n");
        v.append("              <ISDEEMEDPOSITIVE>").append(bankDeemedPositive).append("</ISDEEMEDPOSITIVE>\n");
        v.append("              <AMOUNT>").append(bankAmount).append("</AMOUNT>\n");
        v.append("              <BANKALLOCATIONS.LIST>\n");
        v.append("                <DATE>").append(tallyDate).append("</DATE>\n");
        v.append("                <INSTRUMENTDATE>").append(tallyDate).append("</INSTRUMENTDATE>\n");
        if (!instNum.isEmpty()) {
            v.append("                <INSTRUMENTNUMBER>").append(escapeXml(instNum)).append("</INSTRUMENTNUMBER>\n");
        }
        v.append("                <TRANSACTIONTYPE>").append(escapeXml(txnMode)).append("</TRANSACTIONTYPE>\n");
        v.append("                <PAYMENTFAVOURING>").append(counterLedger).append("</PAYMENTFAVOURING>\n");
        v.append("                <BANKERSDATE>").append(tallyDate).append("</BANKERSDATE>\n");
        v.append("                <AMOUNT>").append(bankAmount).append("</AMOUNT>\n");
        v.append("              </BANKALLOCATIONS.LIST>\n");
        v.append("            </ALLLEDGERENTRIES.LIST>\n");

        v.append("          </VOUCHER>\n");
        v.append("        </TALLYMESSAGE>\n");
        return v.toString();
    }

    public String generateRemoteId(String txId, String date, String amount, String ref, String narration) {
        String raw = String.join("|",
                safe(txId), safe(date), safe(amount), safe(ref), safe(narration));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("BB-");
            for (int i = 0; i < 12; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return hex.toString();
        } catch (Exception e) {
            return "BB-" + Math.abs(raw.hashCode());
        }
    }

    private String normalizeVoucherType(String requestedType, String bankTransactionType) {
        if (requestedType != null) {
            String t = requestedType.trim();
            if (t.equalsIgnoreCase("Payment") || t.equalsIgnoreCase("Receipt") || t.equalsIgnoreCase("Contra")) {
                return t.substring(0, 1).toUpperCase() + t.substring(1).toLowerCase();
            }
        }
        return "DEBIT".equalsIgnoreCase(bankTransactionType) ? "Payment" : "Receipt";
    }

    private String normalizePaymentMode(String requestedMode, String narration, String chequeNumber) {
        if (requestedMode != null && !requestedMode.isBlank()) {
            return requestedMode.trim();
        }
        if (chequeNumber != null && !chequeNumber.isBlank()) {
            return "Cheque";
        }
        String n = safe(narration).toUpperCase();
        if (n.contains("NEFT") || n.contains("RTGS") || n.contains("IMPS") || n.contains("UPI")) {
            return "e-Fund Transfer";
        }
        return "Others";
    }

    private String formatDateForTally(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) {
            return LocalDate.now().format(TALLY_DATE_FMT);
        }
        String cleaned = rawDate.replaceAll("[\\r\\n]+", " ")
                .replaceAll("\\s*-\\s*", "-")
                .trim();
        for (DateTimeFormatter fmt : INPUT_DATE_FMTS) {
            try {
                return LocalDate.parse(cleaned, fmt).format(TALLY_DATE_FMT);
            } catch (Exception ignored) {}
        }
        String digits = cleaned.replaceAll("[^0-9]", "");
        if (digits.length() == 8) {
            // Only accept digits directly if they already look like YYYYMMDD
            if (digits.startsWith("20") || digits.startsWith("19")) {
                return digits;
            }
            // Otherwise assume DDMMYYYY and convert to YYYYMMDD
            return digits.substring(4, 8) + digits.substring(2, 4) + digits.substring(0, 2);
        }
        return LocalDate.now().format(TALLY_DATE_FMT);
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    public String escapeXml(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            // Strip illegal XML 1.0 control characters (keep tab, LF, CR)
            if (c < 0x20 && c != 0x09 && c != 0x0A && c != 0x0D) {
                continue;
            }
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
