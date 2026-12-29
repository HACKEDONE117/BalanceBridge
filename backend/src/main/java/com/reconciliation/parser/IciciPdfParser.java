package com.reconciliation.parser;

import com.reconciliation.model.Transaction;
import com.reconciliation.normalizer.AmountNormalizer;
import com.reconciliation.normalizer.DateNormalizer;
import com.reconciliation.normalizer.DescriptionNormalizer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Coordinate-aware PDF parser specifically designed for ICICI Bank's 8-column
 * tabular statements where cells (date, description, balance) wrap across
 * multiple lines:
 *
 * S.no | Transaction ID | Transaction date | Cheque No | Description | Withdrawal (Dr) | Deposit (Cr) | Available Balance
 */
@Component
public class IciciPdfParser {

    private static final Pattern SNO_PATTERN = Pattern.compile("^\\d{1,6}$");
    private static final Pattern TXN_ID_PATTERN = Pattern.compile("^[A-Za-z]{1,4}\\d{4,}$");
    private static final Pattern AMOUNT_ONLY_PATTERN = Pattern.compile("^-?[\\d,]+\\.\\d{2}$");

    private final DateNormalizer dateNormalizer;
    private final AmountNormalizer amountNormalizer;
    private final DescriptionNormalizer descriptionNormalizer;

    public IciciPdfParser(DateNormalizer dateNormalizer,
                          AmountNormalizer amountNormalizer,
                          DescriptionNormalizer descriptionNormalizer) {
        this.dateNormalizer = dateNormalizer;
        this.amountNormalizer = amountNormalizer;
        this.descriptionNormalizer = descriptionNormalizer;
    }

    public boolean looksLikeIciciFormat(String fullText) {
        if (fullText == null || fullText.isBlank()) return false;
        String lower = fullText.toLowerCase();
        boolean hasWithdrawal = lower.contains("withdrawal");
        boolean hasDeposit = lower.contains("deposit");
        boolean hasTxnId = lower.contains("transaction") && lower.contains("id");
        boolean hasSno = lower.contains("s.no") || lower.contains("sr.no") || lower.contains("s no");
        boolean hasAvailBal = lower.contains("available") && lower.contains("balance");
        return hasWithdrawal && hasDeposit && (hasTxnId || hasSno || hasAvailBal);
    }

    public List<Transaction> parseIciciPdf(byte[] pdfBytes,
                                           String reconciliationId,
                                           String fileId,
                                           String sourceType,
                                           String pdfPassword) throws Exception {
        try (InputStream is = new ByteArrayInputStream(pdfBytes)) {
            PDDocument document;
            if (pdfPassword != null && !pdfPassword.trim().isEmpty()) {
                document = PDDocument.load(is, pdfPassword.trim());
            } else {
                try {
                    document = PDDocument.load(is);
                } catch (InvalidPasswordException ipe) {
                    throw new IllegalArgumentException("PDF is password protected. Please provide the PDF password.");
                }
            }

            try (PDDocument doc = document) {
                TokenCollectorStripper collector = new TokenCollectorStripper();
                collector.setSortByPosition(true);
                collector.getText(doc);
                return extractTransactions(collector.pages, reconciliationId, fileId, sourceType);
            }
        }
    }

    private List<Transaction> extractTransactions(List<List<Token>> pages,
                                                  String reconciliationId,
                                                  String fileId,
                                                  String sourceType) {
        List<Transaction> transactions = new ArrayList<>();
        ColumnLayout activeLayout = null;
        RowAccumulator current = null;
        int fallbackRowNum = 0;

        for (List<Token> pageTokens : pages) {
            if (pageTokens.isEmpty()) continue;
            List<VisualLine> lines = groupIntoLines(pageTokens);

            int startLineIdx = 0;
            for (int i = 0; i < lines.size(); i++) {
                VisualLine line = lines.get(i);
                String lineText = line.joinedText();
                if (isIciciHeaderLine(lineText)) {
                    // Header text can wrap onto 2 lines (e.g., "Transaction" / "ID", "Withdrawal" / "(Dr)")
                    VisualLine nextLine = (i + 1 < lines.size() && isHeaderContinuationLine(lines.get(i + 1).joinedText()))
                            ? lines.get(i + 1) : null;
                    ColumnLayout detected = buildLayout(line, nextLine);
                    if (detected != null) {
                        activeLayout = detected;
                        startLineIdx = (nextLine != null) ? i + 2 : i + 1;
                        break;
                    }
                }
            }

            if (activeLayout == null) continue;

            for (int i = startLineIdx; i < lines.size(); i++) {
                VisualLine line = lines.get(i);
                String fullLineText = line.joinedText().trim();
                if (fullLineText.isEmpty()) continue;

                // Skip repeated table header or footer/disclaimer lines
                if (isIciciHeaderLine(fullLineText) || isHeaderContinuationLine(fullLineText) || isFooterOrNoise(fullLineText)) {
                    continue;
                }

                Map<Col, String> rowCells = assignTokensToColumns(line.tokens, activeLayout);
                String snoCell = rowCells.getOrDefault(Col.SNO, "").trim();
                String txnIdCell = rowCells.getOrDefault(Col.TXN_ID, "").trim();
                String dateCell = rowCells.getOrDefault(Col.DATE, "").trim();
                String chequeCell = rowCells.getOrDefault(Col.CHEQUE, "").trim();
                String descCell = rowCells.getOrDefault(Col.DESC, "").trim();
                String withdrawalCell = rowCells.getOrDefault(Col.WITHDRAWAL, "").trim();
                String depositCell = rowCells.getOrDefault(Col.DEPOSIT, "").trim();
                String balanceCell = rowCells.getOrDefault(Col.BALANCE, "").trim();

                boolean startsNewRow = isNewRowStart(snoCell, txnIdCell, current);

                if (startsNewRow) {
                    if (current != null) {
                        Transaction built = buildTransaction(current, reconciliationId, fileId, sourceType);
                        if (built != null) transactions.add(built);
                    }
                    fallbackRowNum++;
                    int rowNum = SNO_PATTERN.matcher(snoCell).matches() ? Integer.parseInt(snoCell) : fallbackRowNum;
                    current = new RowAccumulator(rowNum);
                }

                if (current == null) continue;

                current.appendTxnId(txnIdCell);
                current.appendDate(dateCell);
                current.appendCheque(chequeCell);
                current.appendDesc(descCell);
                current.appendWithdrawal(withdrawalCell);
                current.appendDeposit(depositCell);
                current.appendBalance(balanceCell);
            }
        }

        if (current != null) {
            Transaction built = buildTransaction(current, reconciliationId, fileId, sourceType);
            if (built != null) transactions.add(built);
        }

        return transactions;
    }

    private boolean isNewRowStart(String snoCell, String txnIdCell, RowAccumulator current) {
        if (!snoCell.isEmpty() && SNO_PATTERN.matcher(snoCell).matches()) {
            return true;
        }
        if (!txnIdCell.isEmpty() && TXN_ID_PATTERN.matcher(txnIdCell).matches()) {
            // If current row already has a different txnId, definitely a new row
            if (current == null || current.txnId.isEmpty() || !current.txnId.toString().trim().equalsIgnoreCase(txnIdCell)) {
                return true;
            }
        }
        return false;
    }

    private Transaction buildTransaction(RowAccumulator row,
                                         String reconciliationId,
                                         String fileId,
                                         String sourceType) {
        String dateRaw = row.date.toString()
                .replaceAll("\\s*-\\s*", "-")
                .replaceAll("\\s+", " ")
                .trim();
        LocalDate txnDate = dateNormalizer.normalizeDate(dateRaw);

        // Join wrapped withdrawal/deposit amounts cleanly
        String withdrawalRaw = row.withdrawal.toString().replaceAll("\\s+", "").trim();
        String depositRaw = row.deposit.toString().replaceAll("\\s+", "").trim();
        String balanceRaw = row.balance.toString().replaceAll("\\s+", "").trim();

        Double withdrawal = parsePositiveAmount(withdrawalRaw);
        Double deposit = parsePositiveAmount(depositRaw);

        if (withdrawal == null && deposit == null) {
            return null;
        }

        String txnType;
        Double amount;
        if (withdrawal != null && withdrawal > 0) {
            txnType = "DEBIT";
            amount = withdrawal;
        } else {
            txnType = "CREDIT";
            amount = deposit;
        }

        // Join wrapped description pieces carefully:
        // If previous piece ended with '-' or '/', don't add a space before the next piece.
        String description = joinWrappedText(row.descParts);
        if (description.isEmpty()) {
            description = row.txnId.length() > 0 ? "ICICI Txn " + row.txnId : "ICICI Bank Transaction";
        }

        String txnId = row.txnId.toString().replaceAll("\\s+", "").trim();
        String chequeNo = row.cheque.toString().replaceAll("\\s+", "").trim();
        String extractedRef = descriptionNormalizer.extractReferenceNumber(description);
        String referenceNumber = !txnId.isEmpty() ? txnId : extractedRef;
        String finalCheque = !chequeNo.isEmpty() ? chequeNo : descriptionNormalizer.extractChequeNumber(description);

        Transaction tx = new Transaction();
        tx.setReconciliationId(reconciliationId);
        tx.setFileId(fileId);
        tx.setSource(sourceType);
        tx.setTransactionDate(txnDate);
        tx.setValueDate(txnDate);
        tx.setRawDescription(description);
        tx.setDescription(description);
        tx.setNormalizedDescription(descriptionNormalizer.normalizeDescription(description));
        tx.setAmount(amount);
        tx.setTransactionType(txnType);
        if ("DEBIT".equals(txnType)) {
            tx.setDebit(amount);
            tx.setCredit(0.0);
        } else {
            tx.setCredit(amount);
            tx.setDebit(0.0);
        }
        tx.setReferenceNumber(referenceNumber);
        tx.setChequeNumber(finalCheque);
        tx.setBalance(parseSignedBalance(balanceRaw));
        tx.setOriginalRowNumber(row.rowNumber);
        return tx;
    }

    private Double parsePositiveAmount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return amountNormalizer.normalizeAmount(raw);
    }

    private Double parseSignedBalance(String raw) {
        if (raw == null || raw.isBlank()) return null;
        boolean negative = raw.startsWith("-") || raw.toUpperCase().endsWith("DR");
        Double absVal = amountNormalizer.normalizeAmount(raw);
        if (absVal == null) return null;
        return negative ? -absVal : absVal;
    }

    private String joinWrappedText(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (sb.length() == 0) {
                sb.append(p);
            } else {
                char prevLast = sb.charAt(sb.length() - 1);
                if (prevLast == '-' || prevLast == '/' || prevLast == '_') {
                    sb.append(p);
                } else {
                    sb.append(' ').append(p);
                }
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private boolean isIciciHeaderLine(String text) {
        String l = text.toLowerCase();
        return (l.contains("withdrawal") && l.contains("deposit"))
                || (l.contains("s.no") && l.contains("transaction") && l.contains("description"));
    }

    private boolean isHeaderContinuationLine(String text) {
        String l = text.toLowerCase().trim();
        if (l.isEmpty()) return false;
        // Must NOT contain a transaction date or decimal amount
        if (AMOUNT_ONLY_PATTERN.matcher(l).matches()) return false;
        return (l.equals("id") || l.equals("date") || l.equals("(dr)") || l.equals("(cr)") || l.equals("balance")
                || (l.contains("(dr)") && l.contains("(cr)"))
                || (l.contains("id") && l.contains("date") && l.contains("balance")));
    }

    private boolean isFooterOrNoise(String text) {
        String l = text.toLowerCase();
        return l.startsWith("page ") || l.contains("this is a computer generated")
                || l.contains("statement of transactions") || l.contains("total ")
                || l.contains("closing balance") || l.contains("opening balance")
                || l.contains("end of statement") || l.contains("please check");
    }

    private ColumnLayout buildLayout(VisualLine headerLine, VisualLine nextLine) {
        List<Token> headerTokens = new ArrayList<>(headerLine.tokens);
        if (nextLine != null) {
            headerTokens.addAll(nextLine.tokens);
        }

        Float xSno = null;
        Float xTxnId = null;
        Float xDate = null;
        Float xCheque = null;
        Float xDesc = null;
        Float xWithdrawal = null;
        Float xDeposit = null;
        Float xBalance = null;

        for (Token t : headerTokens) {
            String w = t.text.toLowerCase().trim();
            if (xSno == null && (w.startsWith("s.no") || w.startsWith("sr.no") || w.equals("sno"))) {
                xSno = t.startX;
            } else if (xTxnId == null && (w.equals("id") || w.startsWith("transaction") && xDate != null)) {
                xTxnId = t.startX;
            } else if (xTxnId == null && w.startsWith("transaction")) {
                // First "Transaction" header is Transaction ID; second is Transaction date
                xTxnId = t.startX;
            } else if (xDate == null && (w.startsWith("date") || (w.startsWith("transaction") && xTxnId != null && t.startX > xTxnId + 15))) {
                xDate = t.startX;
            } else if (xCheque == null && (w.startsWith("cheque") || w.startsWith("chq"))) {
                xCheque = t.startX;
            } else if (xDesc == null && (w.startsWith("description") || w.startsWith("particular") || w.startsWith("narration"))) {
                xDesc = t.startX;
            } else if (xWithdrawal == null && (w.startsWith("withdrawal") || w.equals("(dr)"))) {
                xWithdrawal = t.startX;
            } else if (xDeposit == null && (w.startsWith("deposit") || w.equals("(cr)"))) {
                xDeposit = t.startX;
            } else if (xBalance == null && (w.startsWith("available") || w.startsWith("balance"))) {
                xBalance = t.startX;
            }
        }

        if (xWithdrawal == null || xDeposit == null) {
            return null;
        }

        // Compute ordered column entries using available startX anchors
        List<ColAnchor> anchors = new ArrayList<>();
        if (xSno != null) anchors.add(new ColAnchor(Col.SNO, xSno));
        if (xTxnId != null) anchors.add(new ColAnchor(Col.TXN_ID, xTxnId));
        if (xDate != null) anchors.add(new ColAnchor(Col.DATE, xDate));
        if (xCheque != null) anchors.add(new ColAnchor(Col.CHEQUE, xCheque));
        if (xDesc != null) anchors.add(new ColAnchor(Col.DESC, xDesc));
        anchors.add(new ColAnchor(Col.WITHDRAWAL, xWithdrawal));
        anchors.add(new ColAnchor(Col.DEPOSIT, xDeposit));
        if (xBalance != null) anchors.add(new ColAnchor(Col.BALANCE, xBalance));

        anchors.sort(Comparator.comparing(a -> a.x));
        return new ColumnLayout(anchors);
    }

    private Map<Col, String> assignTokensToColumns(List<Token> tokens, ColumnLayout layout) {
        Map<Col, List<Token>> grouped = new EnumMap<>(Col.class);
        for (Token t : tokens) {
            Col col = layout.findColumn(t.startX);
            grouped.computeIfAbsent(col, k -> new ArrayList<>()).add(t);
        }

        Map<Col, String> result = new EnumMap<>(Col.class);
        for (Map.Entry<Col, List<Token>> entry : grouped.entrySet()) {
            entry.getValue().sort(Comparator.comparing(t -> t.startX));
            StringBuilder sb = new StringBuilder();
            for (Token t : entry.getValue()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(t.text);
            }
            result.put(entry.getKey(), sb.toString().trim());
        }
        return result;
    }

    private List<VisualLine> groupIntoLines(List<Token> tokens) {
        List<Token> sorted = new ArrayList<>(tokens);
        sorted.sort(Comparator.comparing((Token t) -> t.y).thenComparing(t -> t.startX));

        List<VisualLine> lines = new ArrayList<>();
        final float yTolerance = 4.0f;

        for (Token t : sorted) {
            if (lines.isEmpty() || Math.abs(t.y - lines.get(lines.size() - 1).avgY) > yTolerance) {
                lines.add(new VisualLine(t));
            } else {
                lines.get(lines.size() - 1).add(t);
            }
        }
        for (VisualLine vl : lines) {
            vl.tokens.sort(Comparator.comparing(t -> t.startX));
        }
        return lines;
    }

    private enum Col {
        SNO, TXN_ID, DATE, CHEQUE, DESC, WITHDRAWAL, DEPOSIT, BALANCE
    }

    private record ColAnchor(Col col, float x) {}

    private static class ColumnLayout {
        private final List<ColAnchor> anchors;

        ColumnLayout(List<ColAnchor> anchors) {
            this.anchors = anchors;
        }

        /**
         * ICICI PDF headers are centered/left-aligned inside column cells,
         * while numeric amounts can be right/left-aligned slightly left of the
         * header startX. Using a small negative tolerance (12pt) before the
         * next column's startX keeps every cell in its exact column.
         */
        Col findColumn(float tokenX) {
            final float leftPad = 12.0f;
            Col chosen = anchors.get(0).col;
            for (int i = 0; i < anchors.size(); i++) {
                float boundary = anchors.get(i).x - (i == 0 ? 100f : leftPad);
                if (tokenX >= boundary) {
                    chosen = anchors.get(i).col;
                }
            }
            return chosen;
        }
    }

    private static class Token {
        final String text;
        final float startX;
        final float endX;
        final float y;

        Token(String text, float startX, float endX, float y) {
            this.text = text;
            this.startX = startX;
            this.endX = endX;
            this.y = y;
        }
    }

    private static class VisualLine {
        final List<Token> tokens = new ArrayList<>();
        float avgY;

        VisualLine(Token first) {
            tokens.add(first);
            avgY = first.y;
        }

        void add(Token t) {
            avgY = (avgY * tokens.size() + t.y) / (tokens.size() + 1);
            tokens.add(t);
        }

        String joinedText() {
            StringBuilder sb = new StringBuilder();
            for (Token t : tokens) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(t.text);
            }
            return sb.toString();
        }
    }

    private static class RowAccumulator {
        final int rowNumber;
        final StringBuilder txnId = new StringBuilder();
        final StringBuilder date = new StringBuilder();
        final StringBuilder cheque = new StringBuilder();
        final List<String> descParts = new ArrayList<>();
        final StringBuilder withdrawal = new StringBuilder();
        final StringBuilder deposit = new StringBuilder();
        final StringBuilder balance = new StringBuilder();

        RowAccumulator(int rowNumber) {
            this.rowNumber = rowNumber;
        }

        void appendTxnId(String s) { appendField(txnId, s); }
        void appendDate(String s) { appendField(date, s); }
        void appendCheque(String s) { appendField(cheque, s); }
        void appendWithdrawal(String s) { appendField(withdrawal, s); }
        void appendDeposit(String s) { appendField(deposit, s); }
        void appendBalance(String s) { appendField(balance, s); }

        void appendDesc(String s) {
            if (s != null && !s.isBlank()) {
                descParts.add(s.trim());
            }
        }

        private void appendField(StringBuilder sb, String s) {
            if (s == null || s.isBlank()) return;
            if (sb.length() > 0) sb.append(' ');
            sb.append(s.trim());
        }
    }

    private static class TokenCollectorStripper extends PDFTextStripper {
        final List<List<Token>> pages = new ArrayList<>();
        private List<Token> currentPage = new ArrayList<>();

        TokenCollectorStripper() throws IOException {
            super();
        }

        @Override
        protected void startPage(org.apache.pdfbox.pdmodel.PDPage page) throws IOException {
            currentPage = new ArrayList<>();
            pages.add(currentPage);
            super.startPage(page);
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (textPositions == null || textPositions.isEmpty()) return;

            StringBuilder word = new StringBuilder();
            float wordStartX = -1;
            float lastEndX = -1;
            float wordY = -1;

            for (TextPosition tp : textPositions) {
                String ch = tp.getUnicode();
                if (ch == null || ch.isEmpty()) continue;

                float x = tp.getXDirAdj();
                float endX = x + tp.getWidthDirAdj();
                float y = tp.getYDirAdj();
                float spaceWidth = tp.getWidthOfSpace();
                if (spaceWidth <= 0) spaceWidth = 2.5f;

                boolean isSpace = ch.trim().isEmpty();
                boolean bigGap = (lastEndX >= 0) && (x - lastEndX > Math.max(spaceWidth * 0.9f, 2.5f));

                if (isSpace || bigGap) {
                    if (word.length() > 0) {
                        currentPage.add(new Token(word.toString(), wordStartX, lastEndX, wordY));
                        word.setLength(0);
                    }
                    if (!isSpace) {
                        word.append(ch);
                        wordStartX = x;
                        lastEndX = endX;
                        wordY = y;
                    } else {
                        wordStartX = -1;
                        lastEndX = -1;
                    }
                } else {
                    if (word.length() == 0) {
                        wordStartX = x;
                        wordY = y;
                    }
                    word.append(ch);
                    lastEndX = endX;
                }
            }

            if (word.length() > 0) {
                currentPage.add(new Token(word.toString(), wordStartX, lastEndX, wordY));
            }
        }
    }
}
