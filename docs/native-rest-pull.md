# Native REST pull delivery

REST pull delivery lets a receiver backend collect inbound SBD documents and acknowledge them after durable import. It is available starting with the implementation introduced for PHOSS AP 0.15.0; older releases do not expose these endpoints. The forwarding mode supports business documents generally, not only invoices.

## Configuration

```properties
forwarding.mode=pull
phase4.api.requiredtoken=<deployment-managed-secret>
```

Use the existing `X-Token` header over HTTPS. Startup validation requires an API token in pull mode. These are privileged backend/operator APIs: the token grants access across recipients. The optional recipient filter does not provide tenant authorization. Enforce narrower recipient access at the deployment boundary.

Pull is supported only as the primary forwarding mode. Secondary forwarders remain fire-and-forget push sinks. If MLS copying is enabled, configure an explicit non-pull `forwarding.mls-copy.mode`; it cannot inherit the primary pull mode.

`verification.inbound.rejection-forwarding=best-effort` is not supported in pull mode. The default `none` and explicit `retry` policies remain supported. With `retry`, forwarded rejected documents retain their verification verdict and do not trigger a contradictory positive MLS.

## Delivery lifecycle

```text
received -> verification/preparation/correlation -> forwarding -> C4 ACK -> forwarded
```

The AP stores the original SBD and transaction before making the delivery available. Incoming AS4 processing returns without waiting for the backend. An AS4 Receipt confirms transport acceptance, not C4 import: C2 may be `sent` while C3 remains `forwarding`.

The mode reuses the existing schema and statuses. In pull mode, `forwarding` means that AP processing has reached the handoff stage and the document is waiting for collection. Listing and downloading do not change this state. The backend must import idempotently, using the immutable AP transaction ID, and acknowledge only after its own durable commit.

Pending deliveries remain available after failed downloads, backend import failures and AP restarts. Waiting does not increase forwarding attempt counts or exhaust push retries. Unfinished receive processing and deferred verification retain their existing recovery paths.

Normal archival excludes pending `forwarding` rows, regardless of country or reporting status. After acknowledgement, the existing reporting, MLS, archival and retention rules apply. Acknowledgement does not delete the document.

### Changing forwarding modes

All AP instances sharing a database must use the same primary forwarding mode. To change between push and pull:

1. Stop new inbound traffic.
2. Drain all inbound processing and handoffs, including deferred verification and push retries.
3. Stop all AP instances.
4. Change the mode consistently and restart.

The mode is not stored per transaction, and this drain requirement is not automatically enforced. Outstanding push `forwarding` rows cannot be distinguished from pending pull deliveries after an unsafe switch. Pull mode does not run push retries and disables manual inbound replay. Deferred verification retains its separate checked processing paths.

## REST API

All routes use the existing `/api/**` token filter.

| Method | Path | Result |
| --- | --- | --- |
| GET | `/api/inbound/pull` | Page of pending deliveries |
| GET | `/api/inbound/pull/{transactionID}/payload` | Original SBD bytes, `application/octet-stream` |
| POST | `/api/inbound/pull/{transactionID}/ack` | Completed transaction metadata |

`transactionID` is the immutable internal AP UUID, not the SBDH instance ID. IDs and cursors must be canonical lowercase UUID strings. Metadata uses the existing `InboundTransactionResponse` DTO; its transaction ID is serialized as `ID` with the default Jackson 3 configuration.

### Listing deliveries

Optional query parameters:

- `limit`: integer from 1 to 500; default 100.
- `cursor`: exclusive AP transaction ID cursor; omit for the first page.
- `receiverID`: exact URI-encoded recipient participant ID, maximum 512 characters. URL-encode the query parameter and keep it fixed across pages.

The response contains `items` with transaction metadata and `nextCursor`, which is a string or null. Payload bytes are returned only by the payload endpoint. Example with abbreviated metadata:

```json
{
  "items": [{
    "ID": "550e8400-e29b-41d4-a716-446655440000",
    "sbdhInstanceID": "business-instance-id",
    "senderID": "iso6523-actorid-upis::0208:1234567890",
    "receiverID": "iso6523-actorid-upis::0208:0987654321",
    "docTypeID": "busdox-docid-qns::urn:test::Test##urn:test:spec::1.0",
    "processID": "cenbii-procid-ubl::urn:test:process",
    "status": "forwarding",
    "verificationResult": "passed",
    "receivedDT": "2026-01-01T00:00:00Z",
    "completedDT": null
  }],
  "nextCursor": null
}
```

Rows are ordered by ascending AP UUID, not arrival time. When another row is available, `nextCursor` is the last returned ID; null means traversal end. The cursor remains usable after the referenced row is acknowledged or archived.

Start each new polling traversal without a cursor. New UUIDs and newly prepared deliveries may sort before an earlier cursor, so the cursor is not a permanent arrival watermark. A backend can advance past an unsupported or failing document without acknowledging it, then revisit it on a later traversal.

Only prepared `forwarding` rows are listed. Country and reporting status do not affect membership. Unprocessed, deferred, skipped MLS and default-rejected transactions are not exposed. Explicit verification-policy exceptions retain their verdict in the metadata.

### Downloading a document

The payload endpoint returns the original stored SBD bytes with `Cache-Control: no-store`. Downloads are repeatable while the document remains pending and do not acknowledge delivery. There are no claims or leases: a download already in progress may finish while another worker acknowledges the document.

### Acknowledging delivery

POST to the ACK endpoint with no body after durable import. A single atomic update changes `forwarding` to `forwarded`, sets `completedDT` and clears retry/error fields. No ACK history or forwarding-attempt record is written.

Only the caller that completes this update invokes the successful-forwarding callbacks, reporting helper, secondary dispatch and applicable positive MLS logic. Repeated or concurrent acknowledgements do not repeat those effects. A retry after a lost response or normal archival returns `200` while completed metadata is retained. An already-`forwarded` historical push delivery also returns this no-op success; the response does not identify its original forwarding mode.

Example with abbreviated metadata:

```json
{
  "ID": "550e8400-e29b-41d4-a716-446655440000",
  "sbdhInstanceID": "business-instance-id",
  "status": "forwarded",
  "completedDT": "2026-01-01T00:01:00Z"
}
```

ACK is delivery confirmation, not commercial acceptance or country reporting. No country parameter is supported. Country resolution and reporting remain independent; use the existing `/api/inbound/report` operation where needed. Its SBDH-ID contract is unchanged.

### HTTP status codes

| Status | Meaning |
| --- | --- |
| 200 | Successful list/download, completed ACK, or retained transaction already `forwarded` |
| 400 | Invalid ID, cursor, recipient, page size or parameter type |
| 401 | Missing or invalid `X-Token` |
| 404 | Unknown transaction ID, including after retention cleanup |
| 409 | Pull mode disabled or transaction ineligible; payload is unavailable after ACK |
| 500 | Payload/storage failure or unexpected completion-processing error |

## MLS and completion effects

Queueing does not send confirmed C4-delivery MLS (`AP`). ACK follows the existing auto/API trigger policy, rejection suppression, MLS/MLR exclusions and failure-only strategy. HTTP ACK success does not mean an outgoing MLS has already been delivered.

The reception-based `mls.sending.api.timeout` (default five minutes) also applies while pull collection waits, including in auto mode. For a pending delivery, the timeout sends only `AB`, confirming AP custody without completing or failing the handoff. The existing atomic MLS slot arbitrates between timeout and ACK. An earlier fallback is not replaced with `AP` after collection.

### Completion failure boundary

The delivery-state update is atomic, but reporting, callbacks, secondary dispatch and auto-MLS processing run afterwards. A process crash can omit some of those effects. Repeated ACK does not replay or repair them. Archival can also race this processing when the existing reporting/MLS criteria are already satisfied.

The existing reporting and MLS helpers are reused. Retained metadata, logs and the existing operator APIs can support reconciliation, but there is no universal automatic repair mechanism for completion effects. Applications requiring crash-safe, exactly-once external effects need an additional design; this mode guarantees repeatable collection and atomic/idempotent delivery completion.
