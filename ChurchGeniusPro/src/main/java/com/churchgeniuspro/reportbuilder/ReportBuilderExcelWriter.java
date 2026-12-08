package com.churchgeniuspro.reportbuilder;

import com.churchgeniuspro.reportbuilder.ReportBuilderService.Line;
import com.churchgeniuspro.reportbuilder.ReportBuilderService.Report;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;

/**
 * Writes a Report Builder report as an .xlsx workbook (2026-12-08): a title block, a heading
 * row that stays in view, numbers as real number cells, subtotals and the total in bold.
 *
 * <p>Names are written as text cells, never as formulas, so a fund or service called
 * {@code =HYPERLINK(...)} is shown as those characters and cannot run.
 */
public final class ReportBuilderExcelWriter {

    private ReportBuilderExcelWriter() {}

    public static byte[] write(String churchName, Report rep) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Report");
            boolean comparing = rep.compare() != null;
            String numFmt = rep.kind().money ? "#,##0.00;[Red]-#,##0.00" : "#,##0;[Red]-#,##0";

            Font bold = wb.createFont(); bold.setBold(true);
            Font big = wb.createFont(); big.setBold(true); big.setFontHeightInPoints((short) 14);
            CellStyle title = wb.createCellStyle(); title.setFont(big);
            CellStyle head = wb.createCellStyle(); head.setFont(bold);
            CellStyle headRight = wb.createCellStyle(); headRight.setFont(bold); headRight.setAlignment(HorizontalAlignment.RIGHT);
            CellStyle textBold = wb.createCellStyle(); textBold.setFont(bold);
            CellStyle indent = wb.createCellStyle(); indent.setIndention((short) 2);
            short nf = wb.createDataFormat().getFormat(numFmt), pf = wb.createDataFormat().getFormat("0.0\"%\";[Red]-0.0\"%\"");
            CellStyle num = wb.createCellStyle(); num.setDataFormat(nf);
            CellStyle numBold = wb.createCellStyle(); numBold.setDataFormat(nf); numBold.setFont(bold);
            CellStyle pct = wb.createCellStyle(); pct.setDataFormat(pf);
            CellStyle pctBold = wb.createCellStyle(); pctBold.setDataFormat(pf); pctBold.setFont(bold);

            int r = 0;
            text(sh.createRow(r++), 0, churchName == null || churchName.isBlank() ? "Church Genius Pro" : churchName, title);
            text(sh.createRow(r++), 0, rep.kind().title, head);
            text(sh.createRow(r++), 0, "Period: " + rep.period().label(), null);
            if (comparing) text(sh.createRow(r++), 0, "Compared with: " + rep.compare().label(), null);
            r++;

            Row h = sh.createRow(r++);
            text(h, 0, rep.kind().money ? "Category" : "Service", head);
            text(h, 1, comparing ? "This period" : (rep.kind().money ? "Amount" : "Check-ins"), headRight);
            if (comparing) {
                text(h, 2, "Comparison", headRight);
                text(h, 3, "Change", headRight);
                text(h, 4, "Change %", headRight);
            }
            sh.createFreezePane(0, r);

            boolean hasGroups = rep.lines().stream().anyMatch(l -> "group".equals(l.level()));
            for (Line l : rep.lines()) {
                boolean strong = !"item".equals(l.level());
                Row row = sh.createRow(r++);
                text(row, 0, l.label(), strong ? textBold : (hasGroups ? indent : null));
                number(row, 1, l.current(), strong ? numBold : num);
                if (comparing) {
                    number(row, 2, l.previous(), strong ? numBold : num);
                    number(row, 3, l.change(), strong ? numBold : num);
                    if (l.percent() != null) number(row, 4, l.percent(), strong ? pctBold : pct);
                }
            }
            sh.setColumnWidth(0, 44 * 256);
            for (int c = 1; c <= 4; c++) sh.setColumnWidth(c, 18 * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not write the Excel file.", e);
        }
    }

    private static void text(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);          // a string cell: never evaluated as a formula
        if (style != null) c.setCellStyle(style);
    }

    private static void number(Row row, int col, BigDecimal value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? 0d : value.doubleValue());
        c.setCellStyle(style);
    }
}
