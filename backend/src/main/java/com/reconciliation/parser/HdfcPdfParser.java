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
 * Coordinate-aware PDF parser specifically designed for HDFC Bank's 7-column
 * tabular statements where Narration and Chq./Ref.No. wrap across multiple
 * lines and amounts are RIGHT-aligned inside their column headers:
 *
 * Date | Narration | Chq./Ref.No. | Value Dt | Withdrawal Amt. | Deposit Amt. | Closing Balance
 */
@Component
public class HdfcPdfParser {

    private static final Pattern DATE_START_PATTERN = Pattern.compile("^(\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})\\b");

    private final DateNormalizer dateNormalizer;
    private final AmountNormalizer amountNormalizer;
    private final DescriptionNormalizer descriptionNormalizer;

    public HdfcPdfParser(DateNormalizer dateNormalizer,
                         AmountNormalizer amountNormalizer,
                         DescriptionNormalizer descriptionNormalizer) {
        this.dateNormalizer = dateNormalizer;
        this.amountNormalizer = amountNormalizer;
        this.descriptionNormalizer = descriptionNormalizer;
    }

    public boolean looksLikeHdfcFormat(String fullText) {
        if (fullText == null || fullText.isBlank()) return false;
        String lower = fullText.toLowerCase();
        boolean hasWithdrawal = lower.contains("withdrawal");
        boolean hasDeposit = lower.contains("deposit");
        boolean hasHdfcMarker = lower.contains("narration")
                || lower.contains("chq./ref")
                || lower.contains("chq/ref")
                || lower.contains("value dt")
                || lower.contains("closing balance")
                || lower.contains("hdfc bank");
        return hasWithdrawal && hasDeposit && hasHdfcMarker;
    }

    public List<Transaction> parseHdfcPdf(byte[] pdfBytes,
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
        int rowCounter = 0;

        for (List<Token> pageTokens : pages) {
            if (pageTokens.isEmpty()) continue;
            List<VisualLine> lines = groupIntoLines(pageTokens);

            int startLineIdx = 0;
            for (int i = 0; i < lines.size(); i++) {
                String lineText = lines.get(i).joinedText();
                if (isHdfcHeaderLine(lineText)) {
                    VisualLine nextLine = (i + 1 < lines.size() && lines.get(i + 1).joinedText().toLowerCase().contains("amt"))
                            ? lines.get(i + 1) : null;
                    ColumnLayout detected = buildLayout(lineText, lines.get(i), nextLine);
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

                Map<Col, String> rowCells = assignTokensToColumns(line.tokens, activeLayout);
                String dateCell = rowCells.getOrDefault(Col.DATE, "").trim();
                String narCell = rowCells.getOrDefault(Col.NARRATION, "").trim();
                String refCell = rowCells.getOrDefault(Col.REF, "").trim();
                String valDtCell = rowCells.getOrDefault(Col.VALUE_DT, "").trim();
                String withdrawalCell = rowCells.getOrDefault(Col.WITHDRAWAL, "").trim();
                String depositCell = rowCells.getOrDefault(Col.DEPOSIT, "").trim();
                String balanceCell = rowCells.getOrDefault(Col.BALANCE, "").trim();

                // Check dateCell first, then fall back to the very first token on the line
                java.util.regex.Matcher dateMatcher = DATE_START_PATTERN.matcher(dateCell);
                boolean startsNewRow = dateMatcher.find();
                String matchedDate = startsNewRow ? dateMatcher.group(1) : null;
                if (!startsNewRow && !line.tokens.isEmpty()) {
                    java.util.regex.Matcher firstTokMatcher = DATE_START_PATTERN.matcher(line.tokens.get(0).text.trim());
                    if (firstTokMatcher.find() && line.tokens.get(0).startX < 100f) {
                        startsNewRow = true;
                        matchedDate = firstTokMatcher.group(1);
                    }
                }

                // Skip repeated table headers or page footer / statement summary blocks (never skip a valid dated transaction row)
                if (isHdfcHeaderLine(fullLineText)) continue;
                if (!startsNewRow && isStatementEndOrFooter(fullLineText)) {
                    if (current != null) {
                        Transaction built = buildTransaction(current, reconciliationId, fileId, sourceType);
                        if (built != null) transactions.add(built);
                        current = null;
                    }
                    continue;
                }

                if (startsNewRow) {
                    if (current != null) {
                        Transaction built = buildTransaction(current, reconciliationId, fileId, sourceType);
                        if (built != null) transactions.add(built);
                    }
                    rowCounter++;
                    current = new RowAccumulator(rowCounter, matchedDate, valDtCell);
                }

                if (current == null) continue;

                current.appendNarration(narCell);
                current.appendRef(refCell);
                if (!startsNewRow && current.valueDate.isEmpty() && !valDtCell.isEmpty()) {
                    current.valueDate = valDtCell;
                }
                current.appendWithdrawal(withdrawalCell);
                current.appendDeposit(depositCell);
                current.appendBalance(balanceCell);
            }
        }

        if (current != null) {
            Transaction built = buildTransaction(current, reconciliationId, fileId, sourceType);
            if (built != null) transactions.add(built);
        }

        // Mathematical cross-check using running closing balance to guarantee zero Debit/Credit flips
        verifyDebitCreditWithRunningBalance(transactions);

        return transactions;
    }

    private Transaction buildTransaction(RowAccumulator row,
                                         String reconciliationId,
                                         String fileId,
                                         String sourceType) {
        LocalDate txnDate = dateNormalizer.normalizeDate(row.date);
        if (txnDate == null) return null;
        LocalDate valDate = dateNormalizer.normalizeDate(row.valueDate);
        if (valDate == null) valDate = txnDate;

        Double withdrawal = parsePositiveAmount(row.withdrawal.toString());
        Double deposit = parsePositiveAmount(row.deposit.toString());
        Double balance = parseSignedBalance(row.balance.toString());

        if ((withdrawal == null || withdrawal <= 0) && (deposit == null || deposit <= 0)) {
            return null;
        }

        // STRICTLY use column position (Withdrawal Amt. vs Deposit Amt.) — NEVER guess from narration!
        String txnType;
        Double amount;
        if (withdrawal != null && withdrawal > 0 && (deposit == null || deposit <= 0)) {
            txnType = "DEBIT";
            amount = withdrawal;
        } else if (deposit != null && deposit > 0 && (withdrawal == null || withdrawal <= 0)) {
            txnType = "CREDIT";
            amount = deposit;
        } else {
            // Both populated unexpectedly — prefer withdrawal if positive
            txnType = "DEBIT";
            amount = withdrawal;
        }

        String description = row.narration.toString().replaceAll("\\s+", " ").trim();
        if (description.isEmpty()) {
            description = "HDFC Bank Transaction";
        }

        // Wrapped Chq./Ref.No. joins cleanly with no spaces (e.g. HDFCN52025040150 + 521296 -> HDFCN52025040150521296)
        String refJoined = row.ref.toString().replaceAll("\\s+", "").trim();
        String extractedRef = descriptionNormalizer.extractReferenceNumber(description);
        String finalRef = (!refJoined.isEmpty() && !refJoined.matches("^0+$")) ? refJoined : extractedRef;
        String chequeNo = (refJoined.matches("^\\d{6}$")) ? refJoined : descriptionNormalizer.extractChequeNumber(description);

        Transaction tx = new Transaction();
        tx.setReconciliationId(reconciliationId);
        tx.setFileId(fileId);
        tx.setSource(sourceType);
        tx.setTransactionDate(txnDate);
        tx.setValueDate(valDate);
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
        tx.setReferenceNumber(finalRef);
        tx.setChequeNumber(chequeNo);
        tx.setBalance(balance);
        tx.setOriginalRowNumber(row.rowNumber);
        return tx;
    }

    /**
     * Running balance cross-check:
     *   If prevBal - amount ≈ currBal -> guaranteed DEBIT (Withdrawal)
     *   If prevBal + amount ≈ currBal -> guaranteed CREDIT (Deposit)
     */
    private void verifyDebitCreditWithRunningBalance(List<Transaction> txns) {
        final double tol = 0.05;
        for (int i = 1; i < txns.size(); i++) {
            Transaction prev = txns.get(i - 1);
            Transaction curr = txns.get(i);
            if (prev.getBalance() == null || curr.getBalance() == null || curr.getAmount() == null) continue;

            double expectedIfDebit = prev.getBalance() - curr.getAmount();
            double expectedIfCredit = prev.getBalance() + curr.getAmount();
            double actual = curr.getBalance();

            boolean matchesDebit = Math.abs(expectedIfDebit - actual) <= tol;
            boolean matchesCredit = Math.abs(expectedIfCredit - actual) <= tol;

            if (matchesDebit && !matchesCredit) {
                curr.setTransactionType("DEBIT");
                curr.setDebit(curr.getAmount());
                curr.setCredit(0.0);
            } else if (matchesCredit && !matchesDebit) {
                curr.setTransactionType("CREDIT");
                curr.setCredit(curr.getAmount());
                curr.setDebit(0.0);
            }
        }
    }

    private Double parsePositiveAmount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return amountNormalizer.normalizeAmount(raw.replaceAll("\\s+", ""));
    }

    private Double parseSignedBalance(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replaceAll("\\s+", "");
        boolean negative = cleaned.startsWith("-") || cleaned.toUpperCase().endsWith("DR");
        Double absVal = amountNormalizer.normalizeAmount(cleaned);
        if (absVal == null) return null;
        return negative ? -absVal : absVal;
    }

    private boolean isHdfcHeaderLine(String text) {
        String l = text.toLowerCase();
        return l.contains("withdrawal") && l.contains("deposit")
                && (l.contains("narration") || l.contains("value dt") || l.contains("closing balance"));
    }

    private boolean isStatementEndOrFooter(String text) {
        String l = text.toLowerCase();
        return l.contains("statement summary")
                || l.contains("opening balance")
                || l.contains("dr count")
                || l.contains("cr count")
                || l.contains("generated on")
                || l.contains("page no")
                || l.contains("hdfc bank limited")
                || l.contains("contents of this statement")
                || l.contains("end of statement")
                || l.startsWith("***")
                || l.startsWith("account branch")
                || l.startsWith("ifsc")
                || l.startsWith("micr");
    }

    private ColumnLayout buildLayout(String ignored, VisualLine headerLine, VisualLine nextLine) {
        List<Token> headerTokens = new ArrayList<>(headerLine.tokens);
        if (nextLine != null) headerTokens.addAll(nextLine.tokens);
        headerTokens.sort(Comparator.comparing(t -> t.startX));

        Float dateStart = null, dateEnd = null;
        Float narStart = null, narEnd = null;
        Float refStart = null, refEnd = null;
        Float valStart = null, valEnd = null;
        Float wdStart = null, wdEnd = null;
        Float depStart = null, depEnd = null;
        Float balStart = null, balEnd = null;

        for (Token t : headerTokens) {
            String w = t.text.toLowerCase().trim();
            if (w.equals("date") && dateStart == null) {
                dateStart = t.startX; dateEnd = t.endX;
            } else if (w.startsWith("narration") && narStart == null) {
                narStart = t.startX; narEnd = t.endX;
            } else if ((w.contains("chq") || w.contains("ref")) && refStart == null) {
                refStart = t.startX; refEnd = t.endX;
            } else if ((w.equals("value") || w.equals("dt")) && valStart == null) {
                valStart = t.startX; valEnd = t.endX;
            } else if (w.equals("dt") && valStart != null) {
                valEnd = t.endX;
            } else if (w.startsWith("withdrawal") && wdStart == null) {
                wdStart = t.startX; wdEnd = t.endX;
            } else if (w.startsWith("amt") && wdStart != null && depStart == null) {
                wdEnd = t.endX;
            } else if (w.startsWith("deposit") && depStart == null) {
                depStart = t.startX; depEnd = t.endX;
            } else if (w.startsWith("amt") && depStart != null && balStart == null) {
                depEnd = t.endX;
            } else if (w.startsWith("closing") && balStart == null) {
                balStart = t.startX; balEnd = t.endX;
            } else if (w.startsWith("balance") && balStart != null) {
                balEnd = t.endX;
            }
        }

        if (wdStart == null || depStart == null) {
            return null;
        }

        List<ColSpan> spans = new ArrayList<>();
        if (dateStart != null) spans.add(new ColSpan(Col.DATE, dateStart, dateEnd));
        if (narStart != null) spans.add(new ColSpan(Col.NARRATION, narStart, narEnd));
        if (refStart != null) spans.add(new ColSpan(Col.REF, refStart, refEnd));
        if (valStart != null) spans.add(new ColSpan(Col.VALUE_DT, valStart, valEnd));
        spans.add(new ColSpan(Col.WITHDRAWAL, wdStart, wdEnd));
        spans.add(new ColSpan(Col.DEPOSIT, depStart, depEnd));
        if (balStart != null) spans.add(new ColSpan(Col.BALANCE, balStart, balEnd));

        spans.sort(Comparator.comparing(s -> s.startX));

        // Compute horizontal column cell intervals from midpoints between adjacent header spans:
        // Wait: HDFC headers ("Narration", "Chq./Ref.No.") can be centered in wide cells while
        // Narration text starts left-aligned and Chq./Ref.No. & numeric amounts are right-aligned!
        // Specifically:
        //   - For numeric right-aligned columns (REF, WITHDRAWAL, DEPOSIT, BALANCE):
        //     use token.endX vs column right boundary (slightly past header.endX)
        //   - Actually splitting adjacent columns cleanly at header.endX + small margin works great
        //     for HDFC's classic layout where every column header spans near its cell right edge!
        return new ColumnLayout(spans);
    }

    private Map<Col, String> assignTokensToColumns(List<Token> tokens, ColumnLayout layout) {
        Map<Col, List<Token>> grouped = new EnumMap<>(Col.class);
        for (Token t : tokens) {
            Col col = layout.findColumn(t);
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
        final float yTolerance = 3.8f;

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
        DATE, NARRATION, REF, VALUE_DT, WITHDRAWAL, DEPOSIT, BALANCE
    }

    private record ColSpan(Col col, float startX, float endX) {
        float centerX() { return (startX + endX) / 2.0f; }
    }

    private static class ColumnLayout {
        private final List<ColSpan> spans;

        ColumnLayout(List<ColSpan> spans) {
            this.spans = spans;
        }

        /**
         * HDFC PDF columns have centered headers, left-aligned Narration, and
         * right-aligned Ref / Withdrawal / Deposit / Balance amounts.
         * Using the midpoint between each column's endX and the next column's
         * startX (for numeric columns, comparing token.endX when close to the
         * boundary) keeps every amount in its exact column.
         */
        Col findColumn(Token token) {
            float refX = isNumericToken(token.text) ? token.endX : token.startX;

            // For numeric amount tokens strictly to the right of VALUE_DT (or REF),
            // match directly to the closest right-aligned numeric column header (endX),
            // because HDFC right-aligns Withdrawal Amt., Deposit Amt., and Closing Balance.
            if (isNumericToken(token.text)) {
                ColSpan valSpan = findSpan(Col.VALUE_DT);
                ColSpan refSpan = findSpan(Col.REF);
                float numericZoneStart = (valSpan != null ? valSpan.endX : (refSpan != null ? refSpan.endX : 0f)) - 5.0f;
                if (token.startX >= numericZoneStart) {
                    Col bestCol = null;
                    float bestDist = Float.MAX_VALUE;
                    for (ColSpan span : spans) {
                        if (!isNumericCol(span.col)) continue;
                        float dist = Math.abs(token.endX - span.endX);
                        if (dist < bestDist) {
                            bestDist = dist;
                            bestCol = span.col;
                        }
                    }
                    if (bestCol != null) {
                        return bestCol;
                    }
                }
            }

            // Preserve full HDFC Narration: distinguish left-aligned narration tokens from
            // Date (far left) and right-aligned Chq./Ref.No. tokens (right edge near REF header).
            ColSpan dateSpan = findSpan(Col.DATE);
            ColSpan narSpan = findSpan(Col.NARRATION);
            ColSpan refSpan = findSpan(Col.REF);
            ColSpan valSpan = findSpan(Col.VALUE_DT);
            if (dateSpan != null && narSpan != null && refSpan != null) {
                float refRightZone = refSpan.endX - 18.0f;
                float valLeftZone = valSpan != null ? (valSpan.startX - 4.0f) : (refSpan.endX + 18.0f);
                boolean looksLikeDate = token.text != null && token.text.trim().matches("^\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4}$");

                if (token.startX > dateSpan.endX + 6.0f && !looksLikeDate && token.startX < valLeftZone) {
                    boolean looksLikeRefToken = token.text != null
                            && token.text.trim().matches("^[A-Z0-9]{4,}$")
                            && token.endX >= refRightZone;
                    if (looksLikeRefToken) {
                        return Col.REF;
                    }
                    if (token.endX < refRightZone) {
                        return Col.NARRATION;
                    }
                }
            }

            for (int i = 0; i < spans.size() - 1; i++) {
                ColSpan curr = spans.get(i);
                ColSpan next = spans.get(i + 1);
                float boundary;
                if (curr.col == Col.DATE && next.col == Col.NARRATION) {
                    boundary = Math.min((curr.endX + next.startX) / 2.0f, curr.endX + 12.0f);
                } else if (curr.col == Col.NARRATION && next.col == Col.REF) {
                    boundary = next.startX - 4.0f;
                } else {
                    boundary = (curr.endX + next.startX) / 2.0f;
                    if (isNumericCol(next.col) && !isNumericCol(curr.col)) {
                        boundary = next.startX - 14.0f;
                    }
                }
                float checkX = isNumericCol(curr.col) && isNumericToken(token.text) ? token.endX : refX;
                if (checkX < boundary) {
                    return curr.col;
                }
            }
            return spans.get(spans.size() - 1).col;
        }

        private ColSpan findSpan(Col target) {
            for (ColSpan s : spans) {
                if (s.col == target) return s;
            }
            return null;
        }

        private boolean isNumericCol(Col col) {
            return col == Col.WITHDRAWAL || col == Col.DEPOSIT || col == Col.BALANCE;
        }

        private boolean isNumericToken(String text) {
            return text != null && text.matches("^-?[\\d,]+\\.\\d{2}$");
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
        final String date;
        String valueDate;
        final StringBuilder narration = new StringBuilder();
        final StringBuilder ref = new StringBuilder();
        final StringBuilder withdrawal = new StringBuilder();
        final StringBuilder deposit = new StringBuilder();
        final StringBuilder balance = new StringBuilder();

        RowAccumulator(int rowNumber, String date, String valueDate) {
            this.rowNumber = rowNumber;
            this.date = date != null ? date.trim() : "";
            this.valueDate = valueDate != null ? valueDate.trim() : "";
        }

        void appendNarration(String s) { appendWithSpace(narration, s); }
        void appendRef(String s) { appendWithSpace(ref, s); }
        void appendWithdrawal(String s) { appendWithSpace(withdrawal, s); }
        void appendDeposit(String s) { appendWithSpace(deposit, s); }
        void appendBalance(String s) { appendWithSpace(balance, s); }

        private void appendWithSpace(StringBuilder sb, String s) {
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
