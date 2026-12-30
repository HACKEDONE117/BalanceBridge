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

class IciciPdfParserTest {

    private final DateNormalizer dateNormalizer = new DateNormalizer();
    private final AmountNormalizer amountNormalizer = new AmountNormalizer();
    private final DescriptionNormalizer descriptionNormalizer = new DescriptionNormalizer();
    private final IciciPdfParser iciciPdfParser = new IciciPdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer);
    private final HdfcPdfParser hdfcPdfParser = new HdfcPdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer);
    private final PdfParser pdfParser = new PdfParser(dateNormalizer, amountNormalizer, descriptionNormalizer, iciciPdfParser, hdfcPdfParser);

    private byte[] buildSampleIciciPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);

            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                // Header row (wrapped 2 lines just like the uploaded screenshot)
                writeAt(cs, 30, 760, "S.no", true);
                writeAt(cs, 75, 760, "Transaction", true);
                writeAt(cs, 85, 748, "ID", true);
                writeAt(cs, 150, 760, "Transaction", true);
                writeAt(cs, 162, 748, "date", true);
                writeAt(cs, 225, 760, "Cheque No", true);
                writeAt(cs, 295, 760, "Description", true);
                writeAt(cs, 385, 760, "Withdrawal", true);
                writeAt(cs, 400, 748, "(Dr)", true);
                writeAt(cs, 455, 760, "Deposit", true);
                writeAt(cs, 466, 748, "(Cr)", true);
                writeAt(cs, 515, 760, "Available", true);
                writeAt(cs, 518, 748, "Balance", true);

                // Row 1: Deposit (Cr) = 158337.89, wrapped date & description & negative balance
                writeAt(cs, 30, 720, "1", false);
                writeAt(cs, 75, 720, "S8782592", false);
                writeAt(cs, 150, 720, "01-Nov-", false);
                writeAt(cs, 150, 708, "2026", false);
                writeAt(cs, 295, 720, "NEFT-", false);
                writeAt(cs, 295, 708, "AXNPN305", false);
                writeAt(cs, 295, 696, "76558530-", false);
                writeAt(cs, 295, 684, "PHONEPE", false);
                writeAt(cs, 295, 672, "LIMITED-", false);
                writeAt(cs, 295, 660, "PAYMENT", false);
                writeAt(cs, 295, 648, "AGGR", false);
                writeAt(cs, 455, 720, "158337.89", false);
                writeAt(cs, 515, 720, "-", false);
                writeAt(cs, 515, 708, "3457795.70", false);

                // Row 2: Withdrawal (Dr) = 18.88, wrapped date & description & negative balance
                writeAt(cs, 30, 620, "2", false);
                writeAt(cs, 75, 620, "S9461406", false);
                writeAt(cs, 150, 620, "01-Nov-", false);
                writeAt(cs, 150, 608, "2026", false);
                writeAt(cs, 295, 620, "EZY/ICICIPO", false);
                writeAt(cs, 295, 608, "S_BATCH+", false);
                writeAt(cs, 295, 596, "GST_EP055", false);
                writeAt(cs, 295, 584, "386_OCT26", false);
                writeAt(cs, 385, 620, "18.88", false);
                writeAt(cs, 515, 620, "-", false);
                writeAt(cs, 515, 608, "3457814.58", false);
            }

            doc.save(out);
            return out.toByteArray();
        }
    }

    private void writeAt(PDPageContentStream cs, float x, float y, String text, boolean bold) throws Exception {
        cs.beginText();
        cs.setFont(bold ? PDType1Font.HELVETICA_BOLD : PDType1Font.HELVETICA, 9);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    @Test
    void parsesIciciWrapped8ColumnPdfInExplicitAndAutoMode() throws Exception {
        byte[] pdf = buildSampleIciciPdf();

        List<Transaction> explicitTxns = pdfParser.parsePdf(new ByteArrayInputStream(pdf), "r1", "f1", "BANK", null, "ICICI");
        List<Transaction> autoTxns = pdfParser.parsePdf(new ByteArrayInputStream(pdf), "r1", "f1", "BANK", null, "AUTO");

        assertEquals(2, explicitTxns.size());
        assertEquals(2, autoTxns.size());

        Transaction t1 = explicitTxns.get(0);
        assertEquals(LocalDate.of(2026, 11, 1), t1.getTransactionDate());
        assertEquals("CREDIT", t1.getTransactionType());
        assertEquals(158337.89, t1.getAmount(), 0.001);
        assertEquals("S8782592", t1.getReferenceNumber());
        assertEquals(-3457795.70, t1.getBalance(), 0.001);
        assertTrue(t1.getDescription().contains("PHONEPE"));
        assertTrue(t1.getDescription().contains("AXNPN305"));

        Transaction t2 = explicitTxns.get(1);
        assertEquals(LocalDate.of(2026, 11, 1), t2.getTransactionDate());
        assertEquals("DEBIT", t2.getTransactionType());
        assertEquals(18.88, t2.getAmount(), 0.001);
        assertEquals("S9461406", t2.getReferenceNumber());
        assertEquals(-3457814.58, t2.getBalance(), 0.001);
        assertTrue(t2.getDescription().contains("EZY/ICICIPO"));
        assertTrue(t2.getDescription().contains("GST_EP055"));
    }
}
