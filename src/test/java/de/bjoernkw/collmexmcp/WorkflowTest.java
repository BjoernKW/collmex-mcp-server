package de.bjoernkw.collmexmcp;

import static org.junit.jupiter.api.Assertions.*;

import com.github.bjoernkw.collmex.CollmexRecord;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class WorkflowTest {
  private List<CollmexRecord> sent;
  private String memo = "Existing";
  private String locked = "0";

  private CollmexRecord invoice(String position) {
    var fields = new ArrayList<>(Collections.nCopies(95, ""));
    fields.set(0, "42");
    fields.set(1, position);
    fields.set(3, "1");
    fields.set(5, "12");
    fields.set(36, "Invoice text");
    fields.set(37, "Closing text");
    fields.set(38, memo);
    fields.set(44, "20 Offen");
    fields.set(92, locked);
    return new CollmexRecord("CMXINV", fields);
  }

  private final Invoices invoices =
      new Invoices(
          batch -> {
            sent = batch;
            return switch (batch.getFirst().type()) {
              case "INVOICE_GET" -> List.of(invoice("10"), invoice("20"));
              case "OPEN_ITEMS_GET" ->
                  List.of(
                      CollmexRecord.of(
                          "OPEN_ITEM",
                          "1",
                          "2026",
                          "1",
                          "2",
                          "12",
                          "Example",
                          "",
                          "",
                          "42",
                          "20261010",
                          "",
                          "20261110",
                          "",
                          "",
                          "",
                          "",
                          "120,00",
                          "20,00",
                          "100,00"));
              default -> List.of();
            };
          },
          1);
  private final InvoiceTools tools = new InvoiceTools(invoices, new Edits(invoices));
  private final String csv = "Konto;Belegfeld 1;Offener Betrag\r\n12;42;75,00\r\n";

  @Test
  void syncPreservesLinesAndOtherFields() {
    var sync = tools.sync("2026-11-30", csv, List.of("42"));
    var change = sync.preview().changes().getFirst();
    assertEquals("Existing\nDATEV OPOS 2026-11-30 | 75.00", change.newMemo());
    assertEquals(1, tools.apply(sync.edits(), sync.preview().digest()).updatedInvoices());
    assertEquals(List.of("10", "20"), sent.stream().map(r -> r.column(3)).toList());
    for (var row : sent) {
      assertEquals(change.newMemo(), row.column(40));
      assertEquals("Invoice text", row.column(38));
      assertEquals("Closing text", row.column(39));
      for (int i = 1; i <= 96; i++)
        if (!Set.of(1, 2, 3, 5, 38, 39, 40).contains(i)) assertEquals("(NULL)", row.column(i));
    }
    memo = change.newMemo();
    var again = tools.sync("2026-11-30", csv, List.of("42"));
    assertTrue(again.preview().changes().isEmpty());
  }

  @Test
  void refusesStaleLockedOrAmbiguousWrites() {
    var sync = tools.sync("2026-11-30", csv, List.of("42"));
    memo = "Another edit";
    assertThrows(
        IllegalStateException.class, () -> tools.apply(sync.edits(), sync.preview().digest()));
    assertEquals("INVOICE_GET", sent.getFirst().type());
    locked = "1";
    assertThrows(IllegalStateException.class, () -> tools.preview(sync.edits()));
    assertThrows(
        IllegalArgumentException.class,
        () -> tools.sync("2026-11-30", csv + "12;42;25,00", List.of("42")));
  }

  @Test
  void comparesSignedAmountsAndMissingKeys() {
    var diff = tools.compare("2026-11-30", csv + "18;0043;-1.234,50\n");
    assertEquals("DIFFERENT", diff.getFirst().status());
    assertEquals("DATEV_ONLY", diff.getLast().status());
    assertEquals("0043", diff.getLast().key().invoice());
    assertEquals(new BigDecimal("-1234.50"), diff.getLast().datevOpen());
    assertEquals(
        "COLLMEX_ONLY", tools.compare("2026-11-30", "Konto;Belegfeld 1;Saldo").getFirst().status());
    assertEquals("OPEN_ITEMS_GET", sent.getFirst().type());
    assertEquals("20261130", sent.getFirst().column(7));
  }

  @Test
  void readsMonthSpecificSusaAndRejectsWrongCutoff() {
    String susa =
        "\uFEFFSummen- und Saldenliste für November 2026\n"
            + "Konto;Saldo per November Soll;Saldo per November Haben\n"
            + "10001;120,00;\n";
    assertEquals(
        new BigDecimal("20.00"), tools.balance("2026-11-30", susa, "10001", "12").difference());
    assertThrows(
        IllegalArgumentException.class, () -> tools.balance("2026-10-31", susa, "10001", "12"));
    assertThrows(IllegalArgumentException.class, () -> Invoices.amount("1.2345"));
  }
}
