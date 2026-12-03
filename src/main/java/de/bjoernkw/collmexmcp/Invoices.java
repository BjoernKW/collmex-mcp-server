package de.bjoernkw.collmexmcp;

import com.github.bjoernkw.collmex.CollmexRecord;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class Invoices {
  private final Application.Exchange exchange;
  final String company;

  Invoices(Application.Exchange exchange, @Value("${COLLMEX_COMPANY}") int company) {
    if (company <= 0) throw new IllegalArgumentException("Company must be positive");
    this.company = Integer.toString(company);
    this.exchange = exchange;
  }

  record OpenItem(
      String customer,
      String name,
      String invoice,
      String documentDate,
      String due,
      String fiscalYear,
      String booking,
      String position,
      BigDecimal gross,
      BigDecimal paid,
      BigDecimal open) {}

  record Line(
      String invoice,
      String position,
      String customer,
      String date,
      String status,
      String product,
      String description,
      String quantity,
      String unitPrice,
      String memo,
      String reference) {}

  List<CollmexRecord> send(List<CollmexRecord> batch) {
    boolean writes = batch.stream().anyMatch(row -> row.type().equals("CMXINV"));
    String retryAdvice = writes ? " Check the account before retrying this write." : "";
    try {
      return exchange.send(batch);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Collmex exchange interrupted." + retryAdvice, ex);
    } catch (IOException ex) {
      throw new IllegalStateException(
          "Collmex exchange failed." + retryAdvice, ex);
    }
  }

  List<OpenItem> open(LocalDate date) {
    return send(List.of(CollmexRecord.of("OPEN_ITEMS_GET", company, "0", "", "", "", wire(date))))
        .stream()
        .filter(r -> r.type().equals("OPEN_ITEM"))
        .map(
            r -> {
              verifyCompany(r, 2);
              return new OpenItem(
                  r.column(6),
                  r.column(7),
                  r.column(10),
                  r.column(11),
                  r.column(13),
                  r.column(3),
                  r.column(4),
                  r.column(5),
                  amount(r.column(18)),
                  amount(r.column(19)),
                  amount(r.column(20)));
            })
        .toList();
  }

  List<Line> lines(LocalDate from, LocalDate until) {
    if (until.isBefore(from)) throw new IllegalArgumentException("Invalid invoice date range");
    return send(List.of(CollmexRecord.of("INVOICE_GET", "", company, "", wire(from), wire(until))))
        .stream()
        .filter(r -> r.type().equals("CMXINV"))
        .map(
            r -> {
              verifyCompany(r, 5);
              return new Line(
                  r.column(2),
                  r.column(3),
                  r.column(7),
                  r.column(30),
                  r.column(46),
                  r.column(70),
                  r.column(71),
                  r.column(73),
                  r.column(74),
                  r.column(40),
                  r.column(93));
            })
        .toList();
  }

  void verifyCompany(CollmexRecord r, int column) {
    if (!company.equals(r.column(column)))
      throw new IllegalStateException("Unexpected company in Collmex response");
  }

  static String wire(LocalDate date) {
    return date.format(DateTimeFormatter.BASIC_ISO_DATE);
  }

  static BigDecimal amount(String raw) {
    String value = raw.strip();
    if (!value.matches("[+-]?(?:[0-9]+|[0-9]{1,3}(?:\\.[0-9]{3})+)(?:,[0-9]{1,2})?"))
      throw new IllegalArgumentException("Expected a German-format amount");
    return new BigDecimal(value.replace(".", "").replace(',', '.'));
  }
}
