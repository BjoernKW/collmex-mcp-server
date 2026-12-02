package de.bjoernkw.collmexmcp;

import com.github.bjoernkw.collmex.CollmexRecord;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.ai.mcp.annotation.McpToolParam;

@Service
class Edits {
  record Edit(String invoice, String customer, @McpToolParam(required=false) String memo, @McpToolParam(required=false) String reference, @McpToolParam(required=false) boolean appendMemo) {}

  record Change(
      String invoice,
      String customer,
      String oldMemo,
      String newMemo,
      String oldReference,
      String newReference) {}

  record Preview(List<Change> changes, String digest) {}

  record Result(int updatedInvoices, List<List<String>> warnings) {}

  private record Plan(Preview preview, List<CollmexRecord> writes) {}

  private final Invoices invoices;

  Edits(Invoices invoices) {
    this.invoices = invoices;
  }

  Preview preview(List<Edit> edits) {
    return plan(edits).preview();
  }

  synchronized Result apply(List<Edit> edits, String digest) {
    var plan = plan(edits);
    if (!plan.preview().digest().equals(digest))
      throw new IllegalStateException("Preview has changed. Preview the batch again.");
    var response =
        plan.writes().isEmpty() ? List.<CollmexRecord>of() : invoices.send(plan.writes());
    var warnings =
        response.stream()
            .filter(r -> "MESSAGE".equals(r.type()) && "W".equals(r.column(2)))
            .map(CollmexRecord::fields)
            .toList();
    return new Result(plan.preview().changes().size(), warnings);
  }

  private Plan plan(List<Edit> edits) {
    if (edits == null || edits.isEmpty() || edits.size() > 100)
      throw new IllegalArgumentException("Supply 1–100 edits");
    var requests = new ArrayList<CollmexRecord>();
    var byId = new LinkedHashMap<String, Edit>();
    for (var edit : edits) {
      if (edit.invoice() == null
          || !edit.invoice().matches("[1-9][0-9]{0,7}")
          || edit.customer() == null
          || !edit.customer().matches("[0-9]+")
          || byId.put(edit.invoice(), edit) != null)
        throw new IllegalArgumentException("Expected unique invoice numbers and customer IDs");
      check(edit.memo(), 1024);
      check(edit.reference(), 50);
      if (edit.memo() == null && edit.reference() == null)
        throw new IllegalArgumentException("Supply a memo or reference");
      requests.add(
          CollmexRecord.of("INVOICE_GET", edit.invoice(), invoices.company, edit.customer()));
    }
    var groups = new LinkedHashMap<String, List<CollmexRecord>>();
    for (var row : invoices.send(requests)) {
      if (!row.type().equals("CMXINV")) continue;
      invoices.verifyCompany(row, 5);
      var edit = byId.get(row.column(2));
      if (edit == null || !edit.customer().equals(row.column(7)))
        throw new IllegalStateException("Unexpected invoice identity");
      groups.computeIfAbsent(edit.invoice(), k -> new ArrayList<>()).add(row);
    }
    var changes = new ArrayList<Change>();
    var writes = new ArrayList<CollmexRecord>();
    MessageDigest hash;
    try {
      hash = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    for (var edit : edits) {
      var rows = groups.get(edit.invoice());
      if (rows == null)
        throw new IllegalArgumentException("Invoice was not found for the specified customer");
      var first = rows.getFirst();
      String memo = Objects.requireNonNullElse(edit.memo(), first.column(40));
      if (edit.appendMemo() && edit.memo() != null && !first.column(40).isBlank()) {
        memo =
            first.column(40).lines().anyMatch(edit.memo()::equals)
                ? first.column(40)
                : first.column(40) + "\n" + edit.memo();
      }
      if (edit.memo() != null) check(memo, 1024);
      String ref = Objects.requireNonNullElse(edit.reference(), first.column(93));
      boolean changed = !memo.equals(first.column(40)) || !ref.equals(first.column(93));
      var positions = new HashSet<String>();
      for (var row : rows) {
        if (!row.column(3).matches("[1-9][0-9]*")
            || !positions.add(row.column(3))
            || !row.column(94).matches("0( .*)?")
            || !row.column(46).matches("(20|30)( .*)?")
            || !first.column(40).equals(row.column(40))
            || !first.column(93).equals(row.column(93)))
          throw new IllegalStateException(
              "Invoice must be open or overdue, unlocked, with consistent headers and distinct"
                  + " positions");
        hash(hash, Integer.toString(row.fields().size()));
        for (String field : row.fields()) hash(hash, field);
        if (changed) {
          var fields =
              new ArrayList<>(Collections.nCopies(Math.max(95, row.fields().size()), "(NULL)"));
          fields.set(0, edit.invoice());
          fields.set(1, row.column(3));
          fields.set(3, invoices.company);
          // For these text columns Collmex interprets (NULL) as "load the default template".
          fields.set(36, row.column(38));
          fields.set(37, row.column(39));
          if (edit.memo() != null) fields.set(38, memo);
          if (edit.reference() != null) fields.set(91, ref);
          writes.add(new CollmexRecord("CMXINV", fields));
        }
      }
      hash(hash, memo);
      hash(hash, ref);
      if (changed)
        changes.add(
            new Change(
                edit.invoice(), edit.customer(), first.column(40), memo, first.column(93), ref));
    }
    return new Plan(new Preview(changes, HexFormat.of().formatHex(hash.digest())), writes);
  }

  private static void check(String value, int max) {
    if (value != null
        && (value.length() > max
            || "(NULL)".equals(value)
            || !StandardCharsets.ISO_8859_1.newEncoder().canEncode(value)))
      throw new IllegalArgumentException(
          "Field exceeds Collmex limits or uses its reserved sentinel");
  }

  private static void hash(MessageDigest hash, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
    hash.update(bytes);
  }
}
