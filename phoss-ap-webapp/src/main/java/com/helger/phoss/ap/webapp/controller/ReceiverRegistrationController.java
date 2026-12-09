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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.helger.peppolid.IDocumentTypeIdentifier;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.IProcessIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.peppolid.peppol.PeppolIdentifierHelper;
import com.helger.phoss.ap.webapp.config.OpenApiConfig;
import com.helger.smpclient.exception.SMPClientException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Manage receiver registrations on this AP's configured SMP, independently of the delivery queue.
 *
 * @since 0.15.0
 */
@RestController
@RequestMapping ("/api/receivers/{peppolID}")
@Tag (name = "Receiver registration", description = "Manage recipients at this AP through its configured SMP")
@SecurityRequirement (name = OpenApiConfig.SECURITY_SCHEME_NAME)
@ApiResponses ({ @ApiResponse (responseCode = "400", description = "Invalid participant ID or profile set"),
                 @ApiResponse (responseCode = "401", description = "Missing or invalid X-Token"),
                 @ApiResponse (responseCode = "404", description = "Receiver registration disabled"),
                 @ApiResponse (responseCode = "409", description = "Unmanaged group or conflicting profile set"),
                 @ApiResponse (responseCode = "503", description = "SMP operation unavailable or unconfirmed") })
public class ReceiverRegistrationController
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ReceiverRegistrationController.class);
  private static final PeppolIdentifierFactory IDENTIFIER_FACTORY = PeppolIdentifierFactory.INSTANCE;
  private static final Pattern PARTICIPANT_ID_PATTERN = Pattern.compile ("[0-9]{4}:[A-Za-z0-9._-]{1,128}");
  private static final int MAX_PROFILES = 8;
  private static final int MAX_DOCUMENT_ID_LENGTH = 512;
  private static final int MAX_PROCESS_ID_LENGTH = 256;

  private final ReceiverRegistration m_aRegistration;

  public ReceiverRegistrationController (@NonNull final ReceiverRegistration aRegistration)
  {
    m_aRegistration = aRegistration;
  }

  public record DocumentProfile (@Nullable String documentId, @Nullable String processId)
  {
    @JsonAnySetter
    public void rejectUnknownField (@NonNull final String sName, @Nullable final Object aValue)
    {
      throw new IllegalArgumentException ("Unexpected receiver profile field");
    }
  }

  public record ReceiverRegistrationRequest (@Nullable List <@Nullable DocumentProfile> documentTypes)
  {
    @JsonAnySetter
    public void rejectUnknownField (@NonNull final String sName, @Nullable final Object aValue)
    {
      throw new IllegalArgumentException ("Unexpected receiver registration field");
    }
  }

  @FunctionalInterface
  private interface IReceiverOperation
  {
    @NonNull
    ResponseEntity <Void> apply (@NonNull IParticipantIdentifier aParticipantID) throws SMPClientException;
  }

  @GetMapping
  @Operation (summary = "Check if this AP can manage a receiver", description = "Checks only the configured SMP, not the SML.")
  @ApiResponse (responseCode = "204", description = "Absent from the configured SMP or managed by this AP")
  public ResponseEntity <Void> checkReceiver (@PathVariable ("peppolID") @NonNull final String sPeppolID)
  {
    return _withReceiver (sPeppolID, aParticipantID -> {
      m_aRegistration.checkAvailability (aParticipantID);
      return ResponseEntity.noContent ().build ();
    });
  }

  @PutMapping
  @Operation (summary = "Register a receiver",
              description = "Publish the requested document and process IDs using this AP's AS4 address and certificate.")
  @ApiResponse (responseCode = "204", description = "All requested profiles published")
  public ResponseEntity <Void> registerReceiver (@PathVariable ("peppolID") @NonNull final String sPeppolID,
                                                 @RequestBody (required = false) @Nullable final ReceiverRegistrationRequest aRequest)
  {
    return _withReceiver (sPeppolID, aParticipantID -> {
      final List <ReceiverRegistration.Profile> aProfiles = _parseProfiles (aRequest);
      if (aProfiles == null)
        return ResponseEntity.badRequest ().build ();
      m_aRegistration.publish (aParticipantID, aProfiles);
      return ResponseEntity.noContent ().build ();
    });
  }

  @DeleteMapping
  @Operation (summary = "Withdraw a receiver", description = "Does not affect already accepted deliveries.")
  @ApiResponse (responseCode = "204", description = "Withdrawn or already absent")
  public ResponseEntity <Void> withdrawReceiver (@PathVariable ("peppolID") @NonNull final String sPeppolID)
  {
    return _withReceiver (sPeppolID, aParticipantID -> {
      m_aRegistration.withdraw (aParticipantID);
      return ResponseEntity.noContent ().build ();
    });
  }

  @Nullable
  private static List <ReceiverRegistration.Profile> _parseProfiles (@Nullable final ReceiverRegistrationRequest aRequest)
  {
    final List <@Nullable DocumentProfile> aDocumentTypes = aRequest == null ? null : aRequest.documentTypes ();
    if (aDocumentTypes == null || aDocumentTypes.isEmpty () || aDocumentTypes.size () > MAX_PROFILES)
      return null;

    final Set <String> aDocumentIDs = new HashSet <> ();
    final List <ReceiverRegistration.Profile> aProfiles = new ArrayList <> (aDocumentTypes.size ());
    for (final DocumentProfile aProfile : aDocumentTypes)
    {
      if (aProfile == null)
        return null;
      final String sDocumentID = aProfile.documentId ();
      final String sProcessID = aProfile.processId ();
      if (sDocumentID == null || sProcessID == null || sDocumentID.length () > MAX_DOCUMENT_ID_LENGTH ||
          sProcessID.length () > MAX_PROCESS_ID_LENGTH)
        return null;
      final IDocumentTypeIdentifier aDocumentID = IDENTIFIER_FACTORY.parseDocumentTypeIdentifier (sDocumentID);
      final IProcessIdentifier aProcessID = IDENTIFIER_FACTORY.parseProcessIdentifier (sProcessID);
      if (aDocumentID == null || !aDocumentID.hasScheme (PeppolIdentifierHelper.DOCUMENT_TYPE_SCHEME_BUSDOX_DOCID_QNS) ||
          aProcessID == null || !aProcessID.hasScheme (PeppolIdentifierHelper.PROCESS_SCHEME_CENBII_PROCID_UBL) ||
          !aDocumentIDs.add (aDocumentID.getURIEncoded ()))
        return null;
      aProfiles.add (new ReceiverRegistration.Profile (aDocumentID, aProcessID));
    }
    return aProfiles;
  }

  @NonNull
  private ResponseEntity <Void> _withReceiver (@NonNull final String sPeppolID, @NonNull final IReceiverOperation aOperation)
  {
    if (!m_aRegistration.isEnabled ())
      return ResponseEntity.notFound ().build ();
    if (!PARTICIPANT_ID_PATTERN.matcher (sPeppolID).matches ())
      return ResponseEntity.badRequest ().build ();
    final IParticipantIdentifier aParticipantID = IDENTIFIER_FACTORY.createParticipantIdentifierWithDefaultScheme (sPeppolID);
    if (aParticipantID == null)
      return ResponseEntity.badRequest ().build ();

    try
    {
      return aOperation.apply (aParticipantID);
    }
    catch (final ReceiverRegistration.Conflict ex)
    {
      return ResponseEntity.status (HttpStatus.CONFLICT).build ();
    }
    catch (final SMPClientException | RuntimeException ex)
    {
      LOGGER.warn ("SMP receiver operation failed for {} ({})", sPeppolID, ex.getClass ().getSimpleName ());
      return ResponseEntity.status (HttpStatus.SERVICE_UNAVAILABLE).build ();
    }
  }
}
