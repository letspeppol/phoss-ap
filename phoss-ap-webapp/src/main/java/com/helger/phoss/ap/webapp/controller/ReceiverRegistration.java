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

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.hc.core5.util.Timeout;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;

import com.helger.config.fallback.IConfigWithFallback;
import com.helger.http.IHttpClientCredentials;
import com.helger.http.bearerauth.BearerAuthClientCredentials;
import com.helger.peppol.smp.ESMPTransportProfile;
import com.helger.peppolid.IDocumentTypeIdentifier;
import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.IProcessIdentifier;
import com.helger.peppolid.simple.doctype.SimpleDocumentTypeIdentifier;
import com.helger.peppolid.simple.participant.SimpleParticipantIdentifier;
import com.helger.peppolid.simple.process.SimpleProcessIdentifier;
import com.helger.phase4.config.AS4Configuration;
import com.helger.phase4.crypto.AS4CryptoFactoryConfiguration;
import com.helger.phoss.ap.api.codelist.EForwardingMode;
import com.helger.phoss.ap.api.codelist.EReceiverCheckMode;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.helper.HashHelper;
import com.helger.phoss.ap.core.startup.StartupCheckApiToken;
import com.helger.smpclient.exception.SMPClientException;
import com.helger.smpclient.exception.SMPClientNotFoundException;
import com.helger.smpclient.peppol.SMPClient;
import com.helger.smpclient.peppol.utils.W3CEndpointReferenceHelper;
import com.helger.xml.XMLFactory;
import com.helger.xsds.peppol.smp1.EndpointType;
import com.helger.xsds.peppol.smp1.ExtensionType;
import com.helger.xsds.peppol.smp1.ProcessListType;
import com.helger.xsds.peppol.smp1.ProcessType;
import com.helger.xsds.peppol.smp1.ServiceEndpointList;
import com.helger.xsds.peppol.smp1.ServiceGroupType;
import com.helger.xsds.peppol.smp1.ServiceInformationType;
import com.helger.xsds.peppol.smp1.ServiceMetadataReferenceCollectionType;

/**
 * Publish this AP's AS4 endpoint using the stock Peppol SMP API. Service group writes are upserts,
 * so check ownership and serialize mutations within this AP. The SMP must have a single
 * provisioning writer for these groups.
 *
 * @since 0.15.0
 */
@Service
public class ReceiverRegistration
{
  private static final Logger LOGGER = LoggerFactory.getLogger (ReceiverRegistration.class);
  private static final String OWNER_NS = "urn:phoss-ap:receiver-registration:1";

  private volatile Publisher m_aPublisher;

  public ReceiverRegistration ()
  {}

  ReceiverRegistration (@NonNull final Publisher aPublisher)
  {
    m_aPublisher = aPublisher;
  }

  record Profile (@NonNull IDocumentTypeIdentifier documentID, @NonNull IProcessIdentifier processID)
  {}

  static final class Conflict extends RuntimeException
  {}

  boolean isEnabled ()
  {
    if (m_aPublisher != null)
      return true;
    final String sTokenFile = APConfigProvider.getConfig ()
                                            .getAsString (APConfigurationProperties.PEPPOL_RECEIVER_REGISTRATION_SMP_TOKEN_FILE);
    return sTokenFile != null && !sTokenFile.isBlank ();
  }

  // Called under the registration lock, so the SMP client and credentials are initialized once.
  @NonNull
  private Publisher _getPublisher ()
  {
    if (m_aPublisher == null)
    {
      final String sAPToken = APCoreConfig.getPhase4ApiRequiredToken ();
      if (sAPToken == null || sAPToken.isBlank () || sAPToken.length () < StartupCheckApiToken.MIN_TOKEN_LENGTH ||
          StartupCheckApiToken.DEVELOPMENT_TOKEN.equals (sAPToken))
        throw _configurationError ("Receiver registration requires a private AP API token");
      if (APCoreMetaManager.getForwardingMode () != EForwardingMode.PULL)
        throw _configurationError ("Receiver registration requires forwarding.mode=pull");
      final EReceiverCheckMode eReceiverCheck = APCoreConfig.getReceiverCheckMode ();
      if (eReceiverCheck != EReceiverCheckMode.SMP && eReceiverCheck != EReceiverCheckMode.SML)
        throw _configurationError ("Receiver registration requires peppol.receiver-check.mode=smp or sml");
      try
      {
        final IConfigWithFallback aConfig = APConfigProvider.getConfig ();
        final URI aSMPURI = _requireHttpURI (APCoreConfig.getPeppolSmpUrl ());
        if (APCoreConfig.getPeppolStage ().isProduction () && !"https".equals (aSMPURI.getScheme ()))
          throw new IllegalStateException ("SMP writes require HTTPS in production");
        final String sAPEndpoint = _requireHttpURI (AS4Configuration.getThisEndpointAddress ()).toString ();
        final String sContactURL = _requireHttpURI (aConfig.getAsString (APConfigurationProperties.PEPPOL_RECEIVER_REGISTRATION_TECHNICAL_CONTACT_URL)).toString ();
        final String sTokenFile = aConfig.getAsString (APConfigurationProperties.PEPPOL_RECEIVER_REGISTRATION_SMP_TOKEN_FILE);
        if (sTokenFile == null || sTokenFile.isBlank ())
          throw new IllegalStateException ("Missing SMP token file");
        final String sSMPToken = Files.readString (Path.of (sTokenFile)).strip ();
        if (sSMPToken.isEmpty () || sSMPToken.chars ().anyMatch (Character::isWhitespace))
          throw new IllegalStateException ("Invalid SMP token file");

        final X509Certificate aAPCert = (X509Certificate) AS4CryptoFactoryConfiguration.getDefaultInstance ()
                                                                                     .getPrivateKeyEntry ()
                                                                                     .getCertificate ();
        final String sAPCertificate = Base64.getEncoder ().encodeToString (aAPCert.getEncoded ());
        // Use an uncached client with no redirects or automatic write retries.
        final SMPClient aSMPClient = new SMPClient (aSMPURI);
        aSMPClient.httpClientSettings ()
                  .setFollowRedirects (false)
                  .setRetryCount (0)
                  .setConnectTimeout (Timeout.of (APCoreConfig.getPeppolSmpTimeoutConnect ()))
                  .setResponseTimeout (Timeout.of (APCoreConfig.getPeppolSmpTimeoutResponse ()));
        m_aPublisher = new Publisher (aSMPClient, new BearerAuthClientCredentials (sSMPToken), sAPEndpoint, sAPCertificate, sContactURL);
      }
      catch (final Exception ex)
      {
        // Configuration/credential values must not appear in the API or logs.
        LOGGER.warn ("Check the receiver registration settings, SMP URL and AP key configuration ({})", ex.getClass ().getSimpleName ());
        throw new IllegalStateException ("Invalid AP receiver registration configuration");
      }
    }
    return m_aPublisher;
  }

  @NonNull
  private static IllegalStateException _configurationError (@NonNull final String sSafeMessage)
  {
    LOGGER.warn (sSafeMessage);
    return new IllegalStateException (sSafeMessage);
  }

  @NonNull
  private static URI _requireHttpURI (@Nullable final String sURL)
  {
    if (sURL == null)
      throw new IllegalArgumentException ("Missing HTTP(S) URL");
    final URI aURI = URI.create (sURL);
    if (aURI.getHost () == null || !("https".equals (aURI.getScheme ()) || "http".equals (aURI.getScheme ())) ||
        aURI.getUserInfo () != null || aURI.getFragment () != null || aURI.getQuery () != null)
      throw new IllegalArgumentException ("Expected an absolute HTTP(S) URL");
    return aURI;
  }

  synchronized void checkAvailability (@NonNull final IParticipantIdentifier aParticipantID) throws SMPClientException
  {
    final Publisher aPublisher = _getPublisher ();
    final ServiceGroupType aGroup = aPublisher.smpClient ().getServiceGroupOrNull (aParticipantID);
    if (aGroup != null && !aPublisher.owns (aGroup))
      throw new Conflict ();
  }

  synchronized void publish (@NonNull final IParticipantIdentifier aParticipantID,
                             @NonNull final List <Profile> aProfiles) throws SMPClientException
  {
    final Publisher aPublisher = _getPublisher ();
    final SMPClient aSMPClient = aPublisher.smpClient ();
    final IHttpClientCredentials aCredentials = aPublisher.credentials ();
    final ServiceGroupType aExistingGroup = aSMPClient.getServiceGroupOrNull (aParticipantID);
    // Sort the pairs so that ownership checks do not depend on the caller's request order.
    final String sFingerprint = _digest (aProfiles.stream ()
                                                  .map (aProfile -> aProfile.documentID ().getURIEncoded () + "\n" +
                                                                    aProfile.processID ().getURIEncoded ())
                                                  .sorted ()
                                                  .collect (Collectors.joining ("\n")));
    if (aExistingGroup != null && !aPublisher.matches (aExistingGroup, sFingerprint))
      throw new Conflict ();

    try
    {
      if (aExistingGroup == null)
      {
        aSMPClient.saveServiceGroup (aPublisher.createGroup (aParticipantID, sFingerprint), aCredentials);
        if (!aPublisher.matches (aSMPClient.getServiceGroup (aParticipantID), sFingerprint))
          throw new IllegalStateException ("SMP did not confirm the receiver group");
      }
      for (final Profile aProfile : aProfiles)
        aSMPClient.saveServiceInformation (aPublisher.createServiceInformation (aParticipantID, aProfile), aCredentials);
    }
    catch (final SMPClientException | RuntimeException ex)
    {
      if (aExistingGroup == null)
        _cleanupFirstPublication (aPublisher, aParticipantID, sFingerprint);
      throw ex;
    }
  }

  private static void _cleanupFirstPublication (@NonNull final Publisher aPublisher,
                                                @NonNull final IParticipantIdentifier aParticipantID,
                                                @NonNull final String sFingerprint)
  {
    try
    {
      final ServiceGroupType aGroup = aPublisher.smpClient ().getServiceGroupOrNull (aParticipantID);
      if (aGroup != null && aPublisher.matches (aGroup, sFingerprint))
        aPublisher.deleteAndConfirm (aParticipantID);
    }
    catch (final SMPClientException | RuntimeException ex)
    {
      LOGGER.warn ("SMP receiver setup cleanup failed for {}; check the SMP and SML", aParticipantID.getURIEncoded ());
    }
  }

  synchronized void withdraw (@NonNull final IParticipantIdentifier aParticipantID) throws SMPClientException
  {
    final Publisher aPublisher = _getPublisher ();
    final ServiceGroupType aGroup = aPublisher.smpClient ().getServiceGroupOrNull (aParticipantID);
    if (aGroup != null)
    {
      if (!aPublisher.owns (aGroup))
        throw new Conflict ();
      aPublisher.deleteAndConfirm (aParticipantID);
    }
  }

  @NonNull
  private static String _digest (@NonNull final String sValue)
  {
    final byte [] aDigest = HashHelper.createMessageDigest ().digest (sValue.getBytes (StandardCharsets.UTF_8));
    return Base64.getUrlEncoder ().withoutPadding ().encodeToString (aDigest);
  }

  record Publisher (@NonNull SMPClient smpClient,
                    @NonNull IHttpClientCredentials credentials,
                    @NonNull String endpointURL,
                    @NonNull String certificate,
                    @NonNull String contactURL)
  {
    @Nullable
    private Element _getOwnedMarker (@NonNull final ServiceGroupType aGroup)
    {
      final ExtensionType aExtension = aGroup.getExtension ();
      final Element aMarker = aExtension == null ? null : aExtension.getAny ();
      return aMarker != null && OWNER_NS.equals (aMarker.getNamespaceURI ()) &&
             "Receiver".equals (aMarker.getLocalName ()) && _digest (endpointURL).equals (aMarker.getAttribute ("ap"))
             ? aMarker : null;
    }

    boolean owns (@NonNull final ServiceGroupType aGroup)
    {
      return _getOwnedMarker (aGroup) != null;
    }

    boolean matches (@NonNull final ServiceGroupType aGroup, @NonNull final String sFingerprint)
    {
      final Element aMarker = _getOwnedMarker (aGroup);
      return aMarker != null && sFingerprint.equals (aMarker.getAttribute ("profiles"));
    }

    void deleteAndConfirm (@NonNull final IParticipantIdentifier aParticipantID) throws SMPClientException
    {
      try
      {
        smpClient.deleteServiceGroup (aParticipantID, credentials);
      }
      catch (final SMPClientNotFoundException ex)
      {
        // It may already have been removed. Confirm this below.
      }
      if (smpClient.getServiceGroupOrNull (aParticipantID) != null)
        throw new IllegalStateException ("SMP did not confirm receiver withdrawal");
    }

    @NonNull
    ServiceGroupType createGroup (@NonNull final IParticipantIdentifier aParticipantID,
                                  @NonNull final String sFingerprint)
    {
      final ServiceGroupType aGroup = new ServiceGroupType ();
      aGroup.setParticipantIdentifier (new SimpleParticipantIdentifier (aParticipantID));
      aGroup.setServiceMetadataReferenceCollection (new ServiceMetadataReferenceCollectionType ());

      final Element aMarker = XMLFactory.newDocument ().createElementNS (OWNER_NS, "Receiver");
      aMarker.setAttribute ("ap", _digest (endpointURL));
      aMarker.setAttribute ("profiles", sFingerprint);
      final ExtensionType aExtension = new ExtensionType ();
      aExtension.setAny (aMarker);
      aGroup.setExtension (aExtension);
      return aGroup;
    }

    @NonNull
    ServiceInformationType createServiceInformation (@NonNull final IParticipantIdentifier aParticipantID,
                                                     @NonNull final Profile aProfile)
    {
      final EndpointType aEndpoint = new EndpointType ();
      aEndpoint.setTransportProfile (ESMPTransportProfile.TRANSPORT_PROFILE_PEPPOL_AS4_V2.getID ());
      aEndpoint.setEndpointReference (W3CEndpointReferenceHelper.createEndpointReference (endpointURL));
      aEndpoint.setCertificate (certificate);
      aEndpoint.setServiceDescription ("Peppol AS4 receiver");
      aEndpoint.setTechnicalContactUrl (contactURL);

      final ProcessType aProcess = new ProcessType ();
      aProcess.setProcessIdentifier (new SimpleProcessIdentifier (aProfile.processID ()));
      aProcess.setServiceEndpointList (new ServiceEndpointList ());
      aProcess.getServiceEndpointList ().getEndpoint ().add (aEndpoint);

      final ServiceInformationType aServiceInfo = new ServiceInformationType ();
      aServiceInfo.setParticipantIdentifier (new SimpleParticipantIdentifier (aParticipantID));
      aServiceInfo.setDocumentIdentifier (new SimpleDocumentTypeIdentifier (aProfile.documentID ()));
      aServiceInfo.setProcessList (new ProcessListType ());
      aServiceInfo.getProcessList ().getProcess ().add (aProcess);
      return aServiceInfo;
    }
  }
}
