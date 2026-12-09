# Receiver registration

A trusted backend can ask this AP to publish receiving metadata. The AP uses the AS4 address and public certificate it already uses for receiver checks. The SMP stores and signs the metadata and updates the SML. The caller does not need SMP credentials.

## Setup

1. Set `forwarding.mode=pull`. Dedicate this AP's pull queue to one receiving backend: the Let's Peppol Proxy imports valid deliveries even when the recipient's local receiving registration is off or missing. Do not mix in deliveries for another backend.
2. Enable `peppol.receiver-check.mode=smp` or `sml`. Set `peppol.smp.url` to the Peppol-mode phoss-smp this AP should write to, even in `sml` mode. Use HTTPS for production SMP writes and do not cache service-group reads between this AP and the SMP. Set `phase4.endpoint.address` as usual. Configure the SMP's SML connection for public Peppol; leave SML off only on an isolated test SMP.
3. In phoss-smp, create a Bearer API token for a dedicated account with writable REST API access. Mount the token file read-only and set `peppol.receiver-registration.smp-token-file` to its path. Set `peppol.receiver-registration.technical-contact-url` to the operator's support URL. Omit the token file setting to leave the API disabled. Restart the AP after rotating the token or changing provisioning settings.
4. Set a private `phase4.api.requiredtoken`, never the public development token, and restrict the AP API to trusted backends. `X-Token` gives AP-wide access; the caller must authorize companies before making registration requests.

Keep one provisioning writer for these service groups. phoss-smp's PUT operations are upserts, not conditional writes. The AP won't take over existing groups and removes only groups marked as managed by this AS4 endpoint. If the AS4 URL changes, reconcile existing groups before switching it. Normal certificate rotation doesn't change who owns a group, but the SMP must publish the new certificate.

## API

All calls use `X-Token`. The participant path segment takes `scheme:value` without the `iso6523-actorid-upis::` prefix. For example, `/api/receivers/0208%3A0123456789`.

| Request | Result |
| --- | --- |
| `GET /api/receivers/{peppolID}` | `204` if absent from the configured SMP or managed by this AP, `409` for an unmanaged group on that SMP. |
| `PUT /api/receivers/{peppolID}` | `204` when all requested profiles have been published; `409` for an unmanaged group or a different profile set. |
| `DELETE /api/receivers/{peppolID}` | `204` if withdrawn or already absent; `409` for an unmanaged group. |

All three methods return `404` if provisioning is disabled and `503` if the SMP operation is unavailable or could not be confirmed. `GET` does not check the SML or other SMPs. An ID that looks available locally can still be rejected during publication.

`PUT` takes `{"documentTypes":[{"documentId":"busdox-docid-qns::…","processId":"cenbii-procid-ubl::…"}]}`. Send the full document and process identifiers, with one entry per document type and at most eight entries. Retrying the same set is safe, including after a partial update to an already-managed group. To change the set, withdraw it first.

If first publication fails, the AP attempts to remove only a group bearing its ownership and profile-set marker. After an unclear result, inspect the group, its marker and signed profiles on the configured SMP, and verify SML ownership through the SMP operator. Retry the original request if the AP still owns the group, or if both the group and its SML registration are confirmed absent. If the systems disagree, have the SMP operator reconcile them before retrying. Do not remove unrelated groups or edit the SML directly.

**Withdrawal does not require draining the pull queue.** An accepted delivery remains listable, downloadable, and acknowledgeable by its AP transaction UUID after withdrawal. The drain requirement when [switching forwarding modes](native-rest-pull.md) still applies.
