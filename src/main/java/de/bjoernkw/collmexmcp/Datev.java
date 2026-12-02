package de.bjoernkw.collmexmcp;

import java.io.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.commons.csv.*;

final class Datev {
  record Key(String customer, String invoice) {}

  record Difference(Key key, String status, BigDecimal datevOpen, BigDecimal collmexOpen) {}

  record Balance(
      String account,
      String customer,
      BigDecimal datevBalance,
      BigDecimal collmexOpen,
      BigDecimal difference) {}

  static List<CSVRecord> csv(String data) {
    if (data == null || data.length() > 2_000_000)
      throw new IllegalArgumentException("CSV size limit is 2 million characters");
    try (var parser =
        CSVFormat.DEFAULT
            .builder()
            .setDelimiter(';')
            .setIgnoreEmptyLines(true)
            .get()
            .parse(new StringReader(data.replaceFirst("^\uFEFF", "")))) {
      return parser.getRecords();
    } catch (IOException | UncheckedIOException e) {
      throw new IllegalArgumentException("Invalid semicolon CSV");
    }
  }

  static List<Difference> compare(List<Invoices.OpenItem> open, String csv) {
    var rows = csv(csv);
    if (rows.isEmpty()) throw new IllegalArgumentException("Empty OPOS export");
    var header = rows.getFirst().toList();
    int customer = column(header, "Konto", "Debitor", "Kundennummer");
    int invoice = column(header, "Rechnungsnummer", "Rechnungs-Nr.", "Belegfeld 1");
    int amount = column(header, "Offener Betrag", "Offen", "Saldo");
    var datev = new LinkedHashMap<Key, List<BigDecimal>>();
    var collmex = new LinkedHashMap<Key, List<BigDecimal>>();
    for (var row : rows.subList(1, rows.size())) {
      if (row.size() <= Math.max(amount, Math.max(invoice, customer)))
        throw new IllegalArgumentException("Incomplete OPOS row");
      var key = new Key(row.get(customer).strip(), row.get(invoice).strip());
      if (key.customer().isBlank() || key.invoice().isBlank())
        throw new IllegalArgumentException("Missing OPOS key");
      datev.computeIfAbsent(key, k -> new ArrayList<>()).add(Invoices.amount(row.get(amount)));
    }
    for (var item : open)
      collmex
          .computeIfAbsent(new Key(item.customer(), item.invoice()), k -> new ArrayList<>())
          .add(item.open());
    var keys = new LinkedHashSet<>(datev.keySet());
    keys.addAll(collmex.keySet());
    var result = new ArrayList<Difference>();
    for (var key : keys) {
      var a = datev.getOrDefault(key, List.of());
      var b = collmex.getOrDefault(key, List.of());
      String status;
      if (a.size() > 1 || b.size() > 1) status = "AMBIGUOUS";
      else if (a.isEmpty()) status = "COLLMEX_ONLY";
      else if (b.isEmpty()) status = "DATEV_ONLY";
      else status = a.getFirst().compareTo(b.getFirst()) == 0 ? "MATCH" : "DIFFERENT";
      result.add(
          new Difference(
              key,
              status,
              a.size() == 1 ? a.getFirst() : null,
              b.size() == 1 ? b.getFirst() : null));
    }
    return result;
  }

  private static int column(List<String> header, String... names) {
    var matches = new ArrayList<Integer>();
    for (int i = 0; i < header.size(); i++)
      if (List.of(names).contains(header.get(i).strip())) matches.add(i);
    if (matches.size() != 1)
      throw new IllegalArgumentException("Expected one column for " + names[0]);
    return matches.getFirst();
  }

  static Balance balance(
      List<Invoices.OpenItem> open,
      String data,
      LocalDate cutoff,
      String account,
      String customer) {
    if (!cutoff.equals(YearMonth.from(cutoff).atEndOfMonth()))
      throw new IllegalArgumentException("Use the month-end date");
    var rows = csv(data);
    var period = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.GERMAN).format(cutoff);
    if (rows.stream()
        .noneMatch(r -> r.get(0).strip().equals("Summen- und Saldenliste für " + period)))
      throw new IllegalArgumentException("SuSa report period differs from cutoff");
    var header = rows.stream().filter(r -> "Konto".equals(r.get(0))).findFirst().orElseThrow();
    String month = DateTimeFormatter.ofPattern("MMMM", Locale.GERMAN).format(cutoff);
    int debit = column(header.toList(), "Saldo per " + month + " Soll");
    int credit = column(header.toList(), "Saldo per " + month + " Haben");
    var accounts = rows.stream().filter(r -> r.get(0).strip().equals(account)).toList();
    if (accounts.size() != 1)
      throw new IllegalArgumentException("Expected one matching DATEV account");
    var row = accounts.getFirst();
    BigDecimal datev = zeroOrAmount(row.get(debit)).subtract(zeroOrAmount(row.get(credit)));
    BigDecimal actual =
        open.stream()
            .filter(r -> r.customer().equals(customer))
            .map(Invoices.OpenItem::open)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Balance(account, customer, datev, actual, datev.subtract(actual));
  }

  private static BigDecimal zeroOrAmount(String s) {
    return s.isBlank() ? BigDecimal.ZERO : Invoices.amount(s);
  }
}
