package com.reconciliation.integration.tally;

import com.reconciliation.model.Transaction;
import com.reconciliation.normalizer.DescriptionNormalizer;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Component
public class TallyResponseParser {

    private static final DateTimeFormatter TALLY_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private final DescriptionNormalizer descriptionNormalizer;

    public TallyResponseParser(DescriptionNormalizer descriptionNormalizer) {
        this.descriptionNormalizer = descriptionNormalizer;
    }

    public static class ImportResult {
        private int created;
        private int altered;
        private int deleted;
        private int errors;
        private int exceptions;
        private String lineError;

        public int getCreated() { return created; }
        public void setCreated(int created) { this.created = created; }

        public int getAltered() { return altered; }
        public void setAltered(int altered) { this.altered = altered; }

        public int getDeleted() { return deleted; }
        public void setDeleted(int deleted) { this.deleted = deleted; }

        public int getErrors() { return errors; }
        public void setErrors(int errors) { this.errors = errors; }

        public int getExceptions() { return exceptions; }
        public void setExceptions(int exceptions) { this.exceptions = exceptions; }

        public String getLineError() { return lineError; }
        public void setLineError(String lineError) { this.lineError = lineError; }

        public boolean isSuccess() {
            return errors == 0 && exceptions == 0 && (lineError == null || lineError.isBlank()) && (created > 0 || altered > 0);
        }
    }

    public List<String> parseCompanies(String xml) throws Exception {
        Document doc = parseXmlSecure(xml);
        NodeList nodes = doc.getElementsByTagName("COMPANY");
        Set<String> names = new LinkedHashSet<>();

        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element el) {
                String attrName = el.getAttribute("NAME");
                if (attrName != null && !attrName.isBlank()) {
                    names.add(attrName.trim());
                } else {
                    String childName = getDirectChildText(el, "NAME");
                    if (childName != null && !childName.isBlank()) {
                        names.add(childName.trim());
                    }
                }
            }
        }
        return new ArrayList<>(names);
    }

    public List<TallyLedgerInfo> parseLedgers(String xml) throws Exception {
        Document doc = parseXmlSecure(xml);
        NodeList nodes = doc.getElementsByTagName("LEDGER");
        List<TallyLedgerInfo> ledgers = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element el) {
                String name = el.getAttribute("NAME");
                if (name == null || name.isBlank()) {
                    name = getDirectChildText(el, "NAME");
                }
                if (name == null || name.isBlank() || seen.contains(name.trim().toLowerCase())) {
                    continue;
                }
                seen.add(name.trim().toLowerCase());

                String parent = getDirectChildText(el, "PARENT");
                if (parent == null) parent = "";
                String pLower = parent.toLowerCase();
                boolean isBank = pLower.contains("bank");
                ledgers.add(new TallyLedgerInfo(name.trim(), parent.trim(), isBank));
            }
        }

        // Bank accounts first, then alphabetical
        ledgers.sort(Comparator.comparing(TallyLedgerInfo::isBankAccount).reversed()
                .thenComparing(l -> l.getName().toLowerCase()));
        return ledgers;
    }

    public List<Transaction> parseBankVouchers(String xml,
                                               String reconciliationId,
                                               String bankLedgerName,
                                               LocalDate fromDate,
                                               LocalDate toDate) throws Exception {
        Document doc = parseXmlSecure(xml);
        NodeList voucherNodes = doc.getElementsByTagName("VOUCHER");
        List<Transaction> transactions = new ArrayList<>();
        String targetBankLower = bankLedgerName.trim().toLowerCase();
        int row = 1;

        for (int i = 0; i < voucherNodes.getLength(); i++) {
            Node vNode = voucherNodes.item(i);
            if (!(vNode instanceof Element vEl)) continue;

            // Skip optional/cancelled vouchers
            String isOptional = getDirectChildText(vEl, "ISOPTIONAL");
            String isCancelled = getDirectChildText(vEl, "ISCANCELLED");
            if ("Yes".equalsIgnoreCase(isOptional) || "Yes".equalsIgnoreCase(isCancelled)) {
                continue;
            }

            String dateStr = getDirectChildText(vEl, "DATE");
            LocalDate txDate = parseTallyDate(dateStr);
            if (txDate == null) continue;
            if (fromDate != null && txDate.isBefore(fromDate)) continue;
            if (toDate != null && txDate.isAfter(toDate)) continue;

            // Look for matching bank ledger entry inside ALLLEDGERENTRIES.LIST (or LEDGERENTRIES.LIST)
            List<Element> entries = getDirectChildren(vEl, "ALLLEDGERENTRIES.LIST");
            if (entries.isEmpty()) {
                entries = getDirectChildren(vEl, "LEDGERENTRIES.LIST");
            }

            Element bankEntry = null;
            String counterpartName = null;

            for (Element entry : entries) {
                String ledgerName = getDirectChildText(entry, "LEDGERNAME");
                if (ledgerName == null) continue;
                if (ledgerName.trim().equalsIgnoreCase(targetBankLower)) {
                    bankEntry = entry;
                } else if (counterpartName == null && !ledgerName.isBlank()) {
                    counterpartName = ledgerName.trim();
                }
            }

            if (bankEntry == null) continue;

            String amtStr = getDirectChildText(bankEntry, "AMOUNT");
            double rawAmt = parseAmount(amtStr);
            if (rawAmt == 0.0) continue;

            double absAmt = Math.abs(rawAmt);
            String isDeemedPositive = getDirectChildText(bankEntry, "ISDEEMEDPOSITIVE");
            // In Tally XML for a Bank Ledger:
            //   ISDEEMEDPOSITIVE = Yes (or rawAmt < 0) => Bank Debited => Money RECEIVED into bank (CREDIT in bank statement)
            //   ISDEEMEDPOSITIVE = No  (or rawAmt > 0) => Bank Credited => Money PAID from bank (DEBIT in bank statement)
            boolean moneyIntoBank;
            if (isDeemedPositive != null && !isDeemedPositive.isBlank()) {
                moneyIntoBank = "Yes".equalsIgnoreCase(isDeemedPositive);
            } else {
                moneyIntoBank = rawAmt < 0;
            }

            String voucherType = safeText(getDirectChildText(vEl, "VOUCHERTYPENAME"));
            String voucherNo = safeText(getDirectChildText(vEl, "VOUCHERNUMBER"));
            String narration = safeText(getDirectChildText(vEl, "NARRATION"));
            String partyLedger = safeText(getDirectChildText(vEl, "PARTYLEDGERNAME"));
            String guid = safeText(getDirectChildText(vEl, "GUID"));
            String masterId = safeText(getDirectChildText(vEl, "MASTERID"));

            // Extract instrument / cheque number from BANKALLOCATIONS.LIST if available
            String instrumentNo = null;
            List<Element> allocs = getDirectChildren(bankEntry, "BANKALLOCATIONS.LIST");
            if (!allocs.isEmpty()) {
                String inst = getDirectChildText(allocs.get(0), "INSTRUMENTNUMBER");
                if (inst != null && !inst.isBlank()) {
                    instrumentNo = inst.trim();
                }
            }

            // Build meaningful description combining counterpart/party + narration
            String displayParty = (counterpartName != null && !counterpartName.isBlank()) ? counterpartName : partyLedger;
            String combinedDesc = buildDescription(displayParty, narration, voucherType, voucherNo);

            Transaction tx = new Transaction();
            tx.setReconciliationId(reconciliationId);
            tx.setSource("ACCOUNTING");
            tx.setTransactionDate(txDate);
            tx.setDescription(combinedDesc);
            tx.setRawDescription(narration.isBlank() ? combinedDesc : narration);
            tx.setNormalizedDescription(descriptionNormalizer.normalizeDescription(combinedDesc));

            tx.setAmount(absAmt);
            if (moneyIntoBank) {
                tx.setTransactionType("CREDIT");
                tx.setCredit(absAmt);
                tx.setDebit(0.0);
            } else {
                tx.setTransactionType("DEBIT");
                tx.setDebit(absAmt);
                tx.setCredit(0.0);
            }

            String ref = instrumentNo != null ? instrumentNo : descriptionNormalizer.extractReferenceNumber(narration);
            String chq = descriptionNormalizer.extractChequeNumber(instrumentNo != null ? instrumentNo : narration);
            tx.setReferenceNumber(ref);
            tx.setChequeNumber(chq);
            tx.setOriginalRowNumber(row++);
            tx.setExternalRefId(!guid.isBlank() ? guid : masterId);
            tx.setSyncedVoucherType(voucherType);
            tx.setSyncedLedgerName(displayParty);
            tx.setSyncStatus("SYNCED");

            transactions.add(tx);
        }

        return transactions;
    }

    public ImportResult parseImportResult(String xml) {
        ImportResult result = new ImportResult();
        if (xml == null || xml.isBlank()) {
            result.setErrors(1);
            result.setLineError("Empty response from TallyPrime.");
            return result;
        }
        try {
            Document doc = parseXmlSecure(xml);
            result.setCreated(parseIntTag(doc, "CREATED"));
            result.setAltered(parseIntTag(doc, "ALTERED"));
            result.setDeleted(parseIntTag(doc, "DELETED"));
            result.setErrors(parseIntTag(doc, "ERRORS"));
            result.setExceptions(parseIntTag(doc, "EXCEPTIONS"));

            NodeList lineErrNodes = doc.getElementsByTagName("LINEERROR");
            if (lineErrNodes.getLength() > 0) {
                List<String> errs = new ArrayList<>();
                for (int i = 0; i < lineErrNodes.getLength(); i++) {
                    String txt = lineErrNodes.item(i).getTextContent();
                    if (txt != null && !txt.isBlank()) errs.add(txt.trim());
                }
                if (!errs.isEmpty()) {
                    String joined = String.join(" | ", errs);
                    if (joined.toLowerCase().contains("voucher date is missing")) {
                        joined += " (Note: TallyPrime Educational Mode ONLY allows 1st, 2nd, and last day of a month — any other date triggers 'Voucher date is missing'. Also verify your Tally Financial Year via Alt+F2.)";
                    }
                    result.setLineError(joined);
                }
            }
            // Some Tally errors omit <ERRORS> count when returning <LINEERROR> or <STATUS>0</STATUS>
            if (result.getLineError() != null && !result.getLineError().isBlank() && result.getErrors() == 0) {
                result.setErrors(1);
            }
            if (!result.isSuccess() && (result.getLineError() == null || result.getLineError().isBlank())) {
                String compact = xml.replaceAll("\\s+", " ").trim();
                if (compact.length() > 350) compact = compact.substring(0, 350) + "...";
                result.setLineError("Tally response: " + compact);
            }
        } catch (Exception e) {
            result.setErrors(1);
            result.setLineError("Failed to parse Tally XML response: " + e.getMessage());
        }
        return result;
    }

    private Document parseXmlSecure(String xml) throws Exception {
        // Strip invalid XML 1.0 control characters sometimes emitted by Tally (e.g., &#4; or raw control bytes)
        String sanitized = xml.replaceAll("&#x[0-8bBcCeEfF];", "")
                .replaceAll("&#([0-8]|1[12]|1[4-9]|2[0-9]|3[01]);", "")
                .replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "");
        // Remove leading BOM if present
        if (!sanitized.isEmpty() && sanitized.charAt(0) == '\uFEFF') {
            sanitized = sanitized.substring(1);
        }

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(sanitized)));
    }

    private List<Element> getDirectChildren(Element parent, String tagName) {
        List<Element> list = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el && el.getTagName().equalsIgnoreCase(tagName)) {
                list.add(el);
            }
        }
        return list;
    }

    private String getDirectChildText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el && el.getTagName().equalsIgnoreCase(tagName)) {
                return el.getTextContent();
            }
        }
        return null;
    }

    private int parseIntTag(Document doc, String tagName) {
        NodeList list = doc.getElementsByTagName(tagName);
        if (list.getLength() == 0) return 0;
        String val = list.item(0).getTextContent();
        if (val == null || val.isBlank()) return 0;
        try {
            return Integer.parseInt(val.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private LocalDate parseTallyDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.length() >= 8) {
            try {
                return LocalDate.parse(digits.substring(0, 8), TALLY_DATE_FMT);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private double parseAmount(String raw) {
        if (raw == null || raw.isBlank()) return 0.0;
        try {
            return Double.parseDouble(raw.replace(",", "").trim());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private String buildDescription(String party, String narration, String voucherType, String voucherNo) {
        StringBuilder sb = new StringBuilder();
        if (party != null && !party.isBlank()) {
            sb.append(party.trim());
        }
        if (narration != null && !narration.isBlank()) {
            if (!sb.isEmpty()) sb.append(" - ");
            sb.append(narration.trim());
        }
        if (sb.isEmpty()) {
            sb.append(voucherType.isBlank() ? "Tally Voucher" : voucherType);
            if (!voucherNo.isBlank()) sb.append(" #").append(voucherNo);
        }
        return sb.toString();
    }

    private String safeText(String s) {
        return s == null ? "" : s.trim();
    }
}
