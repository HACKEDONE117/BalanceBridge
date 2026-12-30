package com.reconciliation.parser;

import com.reconciliation.model.Transaction;
import com.reconciliation.normalizer.AmountNormalizer;
import com.reconciliation.normalizer.DateNormalizer;
import com.reconciliation.normalizer.DescriptionNormalizer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HdfcPdfParserTest {

    private final DateNormalizer dateNormalizer = new DateNormalizer();
    private final AmountNormalizer amountNormalizer = new AmountNormalizer();
    private final DescriptionNormalizer descriptionNormalizer = new DescriptionNormalizer();
    private final IciciPdfParser iciciPdfParser = new IciciPdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer);
    private final HdfcPdfParser hdfcPdfParser = new HdfcPdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer);
    private final PdfParser pdfParser = new PdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer, iciciPdfParser, hdfcPdfParser);

    private byte[] buildSampleHdfcPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);

            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                // HDFC 7-column header (with realistic column widths matching HDFC PDF)
                writeAt(cs, 24, 760, "Date", true);
                writeAt(cs, 120, 760, "Narration", true);
                writeAt(cs, 260, 760, "Chq./Ref.No.", true);
                writeAt(cs, 325, 760, "Value Dt", true);
                writeAt(cs, 372, 760, "Withdrawal Amt.", true);
                writeAt(cs, 452, 760, "Deposit Amt.", true);
                writeAt(cs, 515, 760, "Closing Balance", true);

                // Row 1: Withdrawal (NO "DR" in narration!) -> MUST be DEBIT
                writeAt(cs, 24, 735, "01/04/25", false);
                writeAt(cs, 68, 735, "50200000003402 27413448_HLIC_INST", false);
                writeRight(cs, 312, 735, "000000000000000");
                writeAt(cs, 325, 735, "01/04/25", false);
                writeRight(cs, 434, 735, "41,667.00");
                writeRight(cs, 574, 735, "338,541.65");

                // Row 2: Wrapped Withdrawal with wrapped Chq./Ref.No.
                writeAt(cs, 24, 710, "01/04/25", false);
                writeAt(cs, 68, 710, "NEFT DR-KKBK0002050-AMBER INDUSTRIES AKO", false);
                writeRight(cs, 312, 710, "HDFCN52025040150");
                writeAt(cs, 325, 710, "01/04/25", false);
                writeRight(cs, 434, 710, "30,968.00");
                writeRight(cs, 574, 710, "307,573.65");

                writeAt(cs, 68, 697, "LA-NETBANK, MUM-HDFCN52025040150521296-V", false);
                writeRight(cs, 312, 697, "521296");
                writeAt(cs, 68, 684, "IJAY TRADERS AKOL", false);

                // Row 3: Deposit (Cr) whose narration contains "-" and "DR" -> MUST be CREDIT!
                writeAt(cs, 24, 658, "02/04/25", false);
                writeAt(cs, 68, 658, "NEFT CR-SBIN0001234-ADDRESS DR-VIJAY", false);
                writeRight(cs, 312, 658, "SBIN520250402999");
                writeAt(cs, 325, 658, "02/04/25", false);
                writeRight(cs, 502, 658, "50,000.00");
                writeRight(cs, 574, 658, "357,573.65");
            }

            doc.save(out);
            return out.toByteArray();
        }
    }

    private void writeAt(PDPageContentStream cs, float x, float y, String text, boolean bold) throws Exception {
        cs.beginText();
        cs.setFont(bold ? PDType1Font.HELVETICA_BOLD : PDType1Font.HELVETICA, 6.5f);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    private void writeRight(PDPageContentStream cs, float rightX, float y, String text) throws Exception {
        float w = PDType1Font.HELVETICA.getStringWidth(text) / 1000f * 6.5f;
        writeAt(cs, rightX - w, y, text, false);
    }

    @Test
    void parsesHdfcWithdrawalsAndDepositsAccuratelyInExplicitAndAutoMode() throws Exception {
        byte[] pdf = buildSampleHdfcPdf();

        List<Transaction> explicitTxns = pdfParser.parsePdf(new ByteArrayInputStream(pdf), "r1", "f1", "BANK", null, "HDFC");
        List<Transaction> autoTxns = pdfParser.parsePdf(new ByteArrayInputStream(pdf), "r1", "f1", "BANK", null, "AUTO");

        assertEquals(3, explicitTxns.size());
        assertEquals(3, autoTxns.size());

        // Row 1: Withdrawal without "DR" in narration MUST be DEBIT
        Transaction t1 = explicitTxns.get(0);
        assertEquals(LocalDate.of(2025, 4, 1), t1.getTransactionDate());
        assertEquals("DEBIT", t1.getTransactionType());
        assertEquals(41667.00, t1.getAmount(), 0.001);
        assertEquals(338541.65, t1.getBalance(), 0.001);
        assertEquals("50200000003402 27413448_HLIC_INST", t1.getDescription());

        // Row 2: Wrapped Withdrawal & wrapped Ref No — exact full narration must be preserved
        Transaction t2 = explicitTxns.get(1);
        assertEquals("DEBIT", t2.getTransactionType());
        assertEquals(30968.00, t2.getAmount(), 0.001);
        assertEquals(307573.65, t2.getBalance(), 0.001);
        assertEquals("HDFCN52025040150521296", t2.getReferenceNumber());
        assertEquals(
                "NEFT DR-KKBK0002050-AMBER INDUSTRIES AKO LA-NETBANK, MUM-HDFCN52025040150521296-V IJAY TRADERS AKOL",
                t2.getDescription()
        );

        // Row 3: Deposit with "-" and "DR" in narration MUST be CREDIT
        Transaction t3 = explicitTxns.get(2);
        assertEquals(LocalDate.of(2025, 4, 2), t3.getTransactionDate());
        assertEquals("CREDIT", t3.getTransactionType());
        assertEquals(50000.00, t3.getAmount(), 0.001);
        assertEquals(357573.65, t3.getBalance(), 0.001);
        assertEquals("SBIN520250402999", t3.getReferenceNumber());
        assertEquals("NEFT CR-SBIN0001234-ADDRESS DR-VIJAY", t3.getDescription());
    }
}
