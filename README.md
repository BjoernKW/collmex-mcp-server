# Collmex invoice MCP server

Use an MCP client such as ChatGPT to inspect sales invoices, compare outstanding receivables against DATEV reports, and make reviewed bulk changes to invoice memos and buyer references. The server uses Java 21, Spring Boot 4.2.0, Spring AI 2.1.0, and the Collmex Java SDK. The endpoint is stateless Streamable HTTP at `/mcp`.

## Build and run

The SDK is currently distributed from source. From a directory containing neither project, build the pinned revision before building this server:

```sh
git clone https://github.com/BjoernKW/collmex-java-sdk.git
git -C collmex-java-sdk checkout 4b0c16c277e84e8833c9e3ce588cb105b986ab4508139b0693931c7dac625fbb
mvn -f collmex-java-sdk/pom.xml clean install
git clone https://github.com/BjoernKW/collmex-mcp-server.git
cd collmex-mcp-server
mvn clean verify
java -jar target/collmex-mcp-server-0.1.0-SNAPSHOT.jar
```

Set the following environment variables before starting the JAR. Tests run without credentials or network access to Collmex/DATEV.

| Variable | Value |
|---|---|
| COLLMEX_TENANT | Collmex account number |
| COLLMEX_COMPANY | Numeric company ID within that account |
| COLLMEX_USERNAME, COLLMEX_PASSWORD | Credentials for the dedicated Collmex API user |
| OAUTH_ISSUER | HTTPS issuer URL of your OAuth provider, e.g. a Keycloak realm |
| OAUTH_SUBJECT | Exact JWT subject of the person authorized to use this single-owner server |
| MCP_RESOURCE | Canonical external MCP URL, e.g. https://invoices.example.com/mcp. Configure this exact audience in the provider. |
| SERVER_ADDRESS, SERVER_PORT | Defaults to 127.0.0.1 and 8080. Bind to a container interface when a private proxy requires it. |

Configure an OAuth authorization-code client with PKCE in your provider, register the redirect URI supplied by ChatGPT, and grant the scope `collmex`. Issue signed JWT access tokens containing the configured audience, subject and scope. The server discovers the issuer's keys and publishes protected-resource metadata at `/.well-known/oauth-protected-resource/mcp`. Serve that route and `/mcp` behind HTTPS on the configured host. The owner scope grants access to all seven tools, including bulk writes.

In a ChatGPT workspace with custom MCP connections enabled, add the external HTTPS MCP URL, choose OAuth, and enter the registered client details. Sign in as the configured owner, refresh the tools, then try “List my open invoices as of 2026-11-30, ordered by due date.” Registration in ChatGPT and deployment are separate from building this project.

## Tools

| Tool | Purpose |
|---|---|
| list_invoices | Invoice lines in an inclusive date range, including status, quantity, unit price, memo and buyer reference |
| list_open_invoices | Customer open items at a cutoff, with original, paid and outstanding amounts, due dates and booking identifiers |
| compare_datev_opos | Match signed invoice balances by exact debtor and invoice number. Reports duplicate, unmatched and discrepant records |
| compare_datev_susa | Compare one explicitly mapped debtor account with a customer's month-end open total |
| preview_datev_sync | Prepare dated memo additions from selected, uniquely matched OPOS rows |
| preview_invoice_edits | Show old/new memos and buyer references and return a digest covering the selected invoice data and changes |
| apply_invoice_edits | Re-read the invoices, verify the preview digest, then send all changed positions in one Collmex transaction |

### Reconcile a month

1. Supply report **text** to the tool, for example from an attached CSV or a connected Drive file in ChatGPT. The server accepts decoded semicolon-delimited CSV, including quoted fields, decimal commas and UTF-8 BOM. Decode Windows-1252 exports before sending. Use a single company and currency for each comparison.
2. With a *Summen- und Saldenliste*, supply the German period title, header and account rows. Specify the month-end, DATEV debtor account and corresponding Collmex customer. The tool reads the month-specific closing debit and credit columns. A general ledger receivables control account cannot establish an individual customer's balance.
3. For invoice-level reconciliation, supply an OPOS snapshot from the same cutoff. Use matching customer identifiers or map the DATEV debtor IDs to Collmex customer numbers first. Supply a signed open amount (credits negative). A minimal input is shown below. Other columns are ignored. If your export uses separate debit and credit columns, convert them to a signed amount first.
4. Review the differences. One-sided entries and duplicate keys require investigation. To record selected results, preview a DATEV sync, inspect the memo changes, then submit the returned edits and digest. The note records the DATEV amount and cutoff. Payment allocation remains a bookkeeping operation. The server reads exported DATEV data and writes selected metadata to Collmex. It does not book payments, change balances, or write back into DATEV.

```csv
Konto;Belegfeld 1;Offener Betrag
10001;42001;1250,00
10002;42002;-80,00
```

Recognized alternate headers include `Debitor` or `Kundennummer`, `Rechnungsnummer` or `Rechnungs-Nr.`, and `Offen` or `Saldo`. Reports containing multiple rows for one debtor/invoice are flagged as ambiguous.

### Bulk edits

Example input for `preview_invoice_edits`:

```json
{"edits":[{"invoice":"42001","customer":"10001","memo":"Reference checked against DATEV","appendMemo":true,"reference":null}]}
```

Null keeps the field. An empty replacement clears it. An appended line already present is skipped. Use the same edits and the returned digest with `apply_invoice_edits`. Up to 100 distinct unlocked, open or overdue invoices can be changed together. The server checks customer and company identity and includes every invoice position. The server preserves invoice and closing text explicitly because Collmex interprets its usual preservation marker as a request to reload templates for those fields. A changed snapshot invalidates the preview. Collmex has no conditional update in this protocol, so avoid editing the same invoices in another client during apply. After a network failure during a write, read back the invoices before retrying. Availability of the invoice and accounting queries depends on the Collmex edition.

[Collmex API and record layouts](https://www.collmex.de/handbuch_pro.html) · [SDK](https://github.com/BjoernKW/collmex-java-sdk) · [Connect a custom MCP server to ChatGPT](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt)
