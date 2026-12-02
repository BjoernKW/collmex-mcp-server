package de.bjoernkw.collmexmcp;

import static org.junit.jupiter.api.Assertions.*;

import com.github.bjoernkw.collmex.CollmexRecord;
import java.net.*;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.convention.TestBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "OAUTH_ISSUER=https://issuer.example",
      "OAUTH_SUBJECT=owner",
      "MCP_RESOURCE=https://mcp.example/mcp",
      "COLLMEX_COMPANY=1"
    })
class EndpointTest {
  @LocalServerPort int port;
  @TestBean JwtDecoder decoder;
  @TestBean Application.Exchange exchange;

  static JwtDecoder decoder() {
    return value -> token(value, "collmex");
  }

  static Application.Exchange exchange() {
    return request -> {
      if (request.getFirst().type().equals("INVOICE_GET")) {
        var fields = new ArrayList<>(Collections.nCopies(95, ""));
        fields.set(0, "42");
        fields.set(1, "10");
        fields.set(3, "1");
        fields.set(5, "12");
        fields.set(44, "20 Offen");
        fields.set(92, "0");
        return List.of(new CollmexRecord("CMXINV", fields));
      }
      if (request.getFirst().type().equals("CMXINV")) return List.of();
      return List.of(
          CollmexRecord.of(
              "OPEN_ITEM",
              "1",
              "2026",
              "1",
              "1",
              "99",
              "Example",
              "",
              "",
              "123",
              "20261101",
              "",
              "20261130",
              "",
              "",
              "",
              "",
              "20,00",
              "5,00",
              "15,00"));
    };
  }

  final HttpClient http = HttpClient.newHttpClient();

  HttpResponse<String> post(String method, String params, String token) throws Exception {
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\""
                        + method
                        + "\",\"params\":"
                        + params
                        + "}"));
    if (token != null) req.header("Authorization", "Bearer " + token);
    return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
  }

  static Jwt token(String subject, String scope) {
    return Jwt.withTokenValue("value")
        .header("alg", "RS256")
        .subject(subject)
        .claim("scope", scope)
        .issuedAt(Instant.now())
        .expiresAt(Instant.now().plusSeconds(120))
        .build();
  }

  @Test
  void protectedToolDiscoveryAndInvocation() throws Exception {
    var unauthorized = post("tools/list", "{}", null);
    assertEquals(401, unauthorized.statusCode());
    assertTrue(
        unauthorized
            .headers()
            .firstValue("WWW-Authenticate")
            .orElseThrow()
            .contains("resource_metadata"));
    var metadata =
        http.send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://127.0.0.1:" + port + "/.well-known/oauth-protected-resource/mcp"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, metadata.statusCode(), metadata.body());
    assertTrue(metadata.body().contains("https://mcp.example/mcp"), metadata.body());
    assertEquals(403, post("tools/list", "{}", "other").statusCode());
    var list = post("tools/list", "{}", "owner");
    assertEquals(200, list.statusCode());
    for (String name :
        List.of(
            "list_open_invoices",
            "list_invoices",
            "compare_datev_opos",
            "compare_datev_susa",
            "preview_datev_sync",
            "preview_invoice_edits",
            "apply_invoice_edits")) assertTrue(list.body().contains(name), list.body());
    var call =
        post(
            "tools/call",
            "{\"name\":\"list_open_invoices\",\"arguments\":{\"asOf\":\"2026-11-30\"}}",
            "owner");
    assertTrue(call.body().contains("Example"), call.body());
  }

  @Test
  void previewsAndAppliesTypedEditOverMcp() throws Exception {
    String edits =
        """
        [{"invoice":"42","customer":"12","memo":"Review note","reference":null,"appendMemo":true}]
        """
            .strip();
    var preview =
        post(
            "tools/call",
            "{\"name\":\"preview_invoice_edits\",\"arguments\":{\"edits\":" + edits + "}}",
            "owner");
    var digest = Pattern.compile("[0-9a-f]{64}").matcher(preview.body());
    assertTrue(digest.find(), preview.body());
    var result =
        post(
            "tools/call",
            "{\"name\":\"apply_invoice_edits\",\"arguments\":{\"edits\":"
                + edits
                + ",\"digest\":\""
                + digest.group()
                + "\"}}",
            "owner");
    assertTrue(result.body().contains("updatedInvoices"), result.body());
  }
}
