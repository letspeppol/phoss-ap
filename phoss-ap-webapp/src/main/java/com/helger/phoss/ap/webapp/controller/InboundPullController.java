/*
 * Copyright (C) 2026 Philip Helger (www.helger.com)
 * philip[at]helger[dot]com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.helger.phoss.ap.webapp.controller;

import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EForwardingMode;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.dto.InboundPullPageResponse;
import com.helger.phoss.ap.api.dto.InboundTransactionResponse;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.inbound.InboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;
import com.helger.phoss.ap.webapp.config.OpenApiConfig;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * REST controller for collecting inbound documents and acknowledging their durable import by C4.
 * Uses the existing API-token security. Recipient filtering does not restrict authorization.
 *
 * @since 0.15.0
 */
@RestController
@RequestMapping ("/api/inbound/pull")
@Tag (name = "Inbound pull", description = "Non-consuming collection and explicit durable-import acknowledgement")
@SecurityRequirement (name = OpenApiConfig.SECURITY_SCHEME_NAME)
@ApiResponses ({ @ApiResponse (responseCode = "400", description = "Invalid ID, cursor, recipient or limit"),
                 @ApiResponse (responseCode = "401", description = "Missing or invalid X-Token"),
                 @ApiResponse (responseCode = "409", description = "Pull mode disabled or transaction ineligible") })
public class InboundPullController
{
  private static final Logger LOGGER = LoggerFactory.getLogger (InboundPullController.class);
  private static final Pattern TRANSACTION_ID_PATTERN = Pattern.compile ("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  private static final int MAX_PAGE_SIZE = 500;
  private static final int MAX_RECEIVER_ID_LENGTH = 512;

  private static boolean _isPullEnabled ()
  {
    return APCoreMetaManager.getForwardingMode () == EForwardingMode.PULL;
  }

  private static boolean _isValidTransactionID (@Nullable final String sID)
  {
    return sID != null && TRANSACTION_ID_PATTERN.matcher (sID).matches ();
  }

  /**
   * Get a bounded page of pending pull deliveries without changing their state.
   *
   * @param sCursor
   *        The exclusive AP transaction ID cursor, or <code>null</code> for the first page.
   * @param sReceiverID
   *        The exact URI-encoded recipient ID to filter by, or <code>null</code> for all recipients.
   * @param nLimit
   *        The maximum page size, from 1 to 500. Defaults to 100.
   * @return The delivery page, 400 for invalid parameters, or 409 if pull mode is disabled.
   */
  @GetMapping
  @Operation (summary = "List pending pull deliveries",
              description = "Non-consuming, ascending immutable AP ID keyset traversal. Limit 1..500 (default 100). " +
                            "Keep receiverID fixed across pages. Restart without a cursor on each polling traversal; " +
                            "new arrivals may sort behind an old cursor. Country/reporting do not filter the queue.")
  public ResponseEntity <InboundPullPageResponse> getPendingDeliveries (@RequestParam (name = "cursor", required = false) final String sCursor,
                                                                       @RequestParam (name = "receiverID", required = false) final String sReceiverID,
                                                                       @RequestParam (name = "limit", defaultValue = "100") final int nLimit)
  {
    if (!_isPullEnabled ())
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();
    if (nLimit < 1 || nLimit > MAX_PAGE_SIZE || (sCursor != null && !_isValidTransactionID (sCursor)))
      return ResponseEntity.badRequest ().build ();
    if (sReceiverID != null &&
        (sReceiverID.length () > MAX_RECEIVER_ID_LENGTH ||
         APBasicMetaManager.getIdentifierFactory ().parseParticipantIdentifier (sReceiverID) == null))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransactionManager aTxMgr = APJdbcMetaManager.getInboundTransactionMgr ();
    // Read one additional row to determine whether a next page exists.
    final ICommonsList <IInboundTransaction> aRows = aTxMgr.getPendingPullDeliveries (sCursor, sReceiverID, nLimit + 1);
    final boolean bHasMore = aRows.size () > nLimit;
    final ICommonsList <InboundTransactionResponse> aItems = new CommonsArrayList <> ();
    final int nItemCount = Math.min (aRows.size (), nLimit);
    for (int i = 0; i < nItemCount; ++i)
      aItems.add (InboundTransactionResponse.fromDomain (aRows.get (i)));

    return ResponseEntity.ok (new InboundPullPageResponse (aItems, bHasMore ? aItems.getLast ().getID () : null));
  }

  /**
   * Read the original stored SBD of a pending delivery. Downloading does not acknowledge delivery.
   *
   * @param sID
   *        The immutable AP transaction ID. May not be <code>null</code>.
   * @return The original SBD bytes, 400 for an invalid ID, 404 if unknown, 409 if ineligible or pull
   *         mode is disabled, or 500 if the stored payload cannot be read.
   */
  @GetMapping (value = "/{transactionID}/payload", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  @Operation (summary = "Download the original stored SBD without consuming or changing delivery state")
  @ApiResponse (responseCode = "404", description = "Unknown AP transaction ID")
  public ResponseEntity <byte []> getPayload (@PathVariable ("transactionID") final String sID)
  {
    if (!_isPullEnabled ())
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();
    if (!_isValidTransactionID (sID))
      return ResponseEntity.badRequest ().build ();

    final IInboundTransaction aTx = APJdbcMetaManager.getInboundTransactionMgr ().getByIDIncludingArchive (sID);
    if (aTx == null)
      return ResponseEntity.notFound ().build ();
    if (aTx.getStatus () != EInboundStatus.FORWARDING)
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();

    try
    {
      final byte [] aBytes = APBasicMetaManager.getDocPayloadMgr ().readDocument (aTx.getDocumentPath ());
      if (aBytes == null)
        return ResponseEntity.internalServerError ().build ();
      return ResponseEntity.ok ()
                           .contentType (MediaType.APPLICATION_OCTET_STREAM)
                           .header ("Cache-Control", "no-store")
                           .body (aBytes);
    }
    catch (final Exception ex)
    {
      LOGGER.error ("Failed to read pull payload for transaction '" + sID + "'", ex);
      return ResponseEntity.internalServerError ().build ();
    }
  }

  /**
   * Acknowledge durable C4 import. Only the first acknowledgement invokes completion effects;
   * subsequent acknowledgements return the retained completed metadata without repeating them.
   *
   * @param sID
   *        The immutable AP transaction ID. May not be <code>null</code>.
   * @return The completed transaction metadata, 400 for an invalid ID, 404 if unknown, or 409 if
   *         ineligible or pull mode is disabled.
   */
  @PostMapping ("/{transactionID}/ack")
  @Operation (summary = "Acknowledge successful durable C4 import",
              description = "Atomic/idempotent delivery completion, not deletion, country reporting or commercial acceptance. " +
                            "Already-forwarded IDs return 200 while metadata is retained, including archival; " +
                            "this is a no-op, not proof of historical pull delivery. Only the winner " +
                            "invokes completion effects. HTTP success does not mean an outgoing MLS was delivered. " +
                            "No body or country parameter; use the independent reporting API when needed.")
  @ApiResponses ({ @ApiResponse (responseCode = "200", description = "Acknowledged, or already forwarded"),
                   @ApiResponse (responseCode = "404", description = "Unknown or expired AP transaction ID") })
  public ResponseEntity <InboundTransactionResponse> acknowledgeDelivery (@PathVariable ("transactionID") final String sID)
  {
    if (!_isPullEnabled ())
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();
    if (!_isValidTransactionID (sID))
      return ResponseEntity.badRequest ().build ();

    InboundOrchestrator.acknowledgePullDelivery (sID);
    final IInboundTransaction aTx = APJdbcMetaManager.getInboundTransactionMgr ().getByIDIncludingArchive (sID);
    if (aTx == null)
      return ResponseEntity.notFound ().build ();
    if (aTx.getStatus () != EInboundStatus.FORWARDED)
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();
    return ResponseEntity.ok (InboundTransactionResponse.fromDomain (aTx));
  }
}
