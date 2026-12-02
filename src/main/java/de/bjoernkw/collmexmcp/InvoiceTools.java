package de.bjoernkw.collmexmcp;

import java.time.LocalDate;
import java.util.*;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

@Component
public class InvoiceTools {
  private final Invoices invoices;
  private final Edits edits;

  InvoiceTools(Invoices invoices, Edits edits) {
    this.invoices = invoices;
    this.edits = edits;
  }

  @McpTool(
      name = "list_invoices",
      description =
          "List sales invoice lines in an inclusive ISO date range, including item prices, metadata"
              + " and document status.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public List<Invoices.Line> listInvoices(String from, String through) {
    return invoices.lines(LocalDate.parse(from), LocalDate.parse(through));
  }

  @McpTool(
      name = "list_open_invoices",
      description =
          "List receivable positions at the ISO cutoff date with invoice, customer, due date,"
              + " original, paid and outstanding amounts.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public List<Invoices.OpenItem> openInvoices(String asOf) {
    return invoices.open(LocalDate.parse(asOf));
  }

  @McpTool(
      name = "compare_datev_opos",
      description =
          "Compare a single company's same-currency, same-date signed DATEV debtor OPOS CSV against"
              + " Collmex. Return matches, differences, ambiguous and one-sided items.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public List<Datev.Difference> compare(String asOf, String csv) {
    return Datev.compare(invoices.open(LocalDate.parse(asOf)), csv);
  }

  @McpTool(
      name = "compare_datev_susa",
      description =
          "Compare one DATEV SuSa debtor account's month-end balance with a mapped Collmex"
              + " customer's total outstanding. Input German semicolon CSV including period title.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public Datev.Balance balance(
      String monthEnd, String csv, String datevAccount, String collmexCustomer) {
    var date = LocalDate.parse(monthEnd);
    return Datev.balance(invoices.open(date), csv, date, datevAccount, collmexCustomer);
  }

  public record Sync(List<Edits.Edit> edits, Edits.Preview preview) {}

  @McpTool(
      name = "preview_datev_sync",
      description =
          "Prepare internal memo additions with the DATEV open amount and cutoff for selected"
              + " unique OPOS matches or differences. Pass the returned edits and digest to"
              + " apply_invoice_edits after review.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public Sync sync(String asOf, String csv, List<String> invoiceNumbers) {
    if (invoiceNumbers == null
        || invoiceNumbers.isEmpty()
        || invoiceNumbers.size() > 100
        || new HashSet<>(invoiceNumbers).size() != invoiceNumbers.size())
      throw new IllegalArgumentException("Select 1–100 distinct invoices");
    var differences = compare(asOf, csv);
    var selected = new ArrayList<Edits.Edit>();
    for (String id : invoiceNumbers) {
      var rows = differences.stream().filter(r -> r.key().invoice().equals(id)).toList();
      if (rows.size() != 1 || !Set.of("MATCH", "DIFFERENT").contains(rows.getFirst().status()))
        throw new IllegalArgumentException("Selected invoice lacks a unique match in both systems");
      var item = rows.getFirst();
      String memo = "DATEV OPOS " + asOf + " | " + item.datevOpen().setScale(2).toPlainString();
      selected.add(new Edits.Edit(id, item.key().customer(), memo, null, true));
    }
    return new Sync(selected, edits.preview(selected));
  }

  @McpTool(
      name = "preview_invoice_edits",
      description =
          "Preview bulk internal memo or buyer reference edits on unlocked open/overdue invoices."
              + " Null retains a field. Empty text clears it. appendMemo adds a line.",
      annotations = @McpAnnotations(readOnlyHint = true))
  public Edits.Preview preview(List<Edits.Edit> edits) {
    return this.edits.preview(edits);
  }

  @McpTool(
      name = "apply_invoice_edits",
      description =
          "Re-read the selected invoices and apply the reviewed memo/reference changes in one"
              + " Collmex transaction.",
      annotations = @McpAnnotations(readOnlyHint = false, destructiveHint = true))
  public Edits.Result apply(
      List<Edits.Edit> edits,
      @McpToolParam(description = "Digest returned by the preview") String digest) {
    return this.edits.apply(edits, digest);
  }
}
