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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.helger.config.fallback.IConfigWithFallback;
import com.helger.http.bearerauth.BearerAuthClientCredentials;
import com.helger.phoss.ap.api.codelist.EForwardingMode;
import com.helger.phoss.ap.api.config.APConfigProvider;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.startup.StartupCheckApiToken;
import com.helger.smpclient.peppol.SMPClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class ReceiverRegistrationControllerTest
{
  private static final String PATH = "/api/receivers/0208:0123456789";
  private static final String AP_TOKEN = "private-test-api-token";
  private static final URI ENCODED_PATH = URI.create ("/api/receivers/0208%3A0123456789");
  private static final String INVOICE = _profile ("Invoice", "billing");
  private static final String PROFILES = String.join (",", INVOICE, _profile ("CreditNote", "billing"),
                                                     _profile ("Invoice", "selfbilling"), _profile ("CreditNote", "selfbilling"));
  private final Map <String, String> m_aMetadata = new ConcurrentHashMap <> ();
  private volatile String m_sGroup;
  private volatile boolean m_bRejectSelfBilling;
  private volatile boolean m_bIgnoreDelete;
  private HttpServer m_aServer;
  private MockMvc m_aMVC;

  private static String _profile (final String sDocument, final String sType)
  {
    return """
           {"documentId":"busdox-docid-qns::urn:oasis:names:specification:ubl:schema:xsd:%s-2::%s##urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:%s:3.0::2.1",
            "processId":"cenbii-procid-ubl::urn:fdc:peppol.eu:2017:poacc:%s:01:1.0"}
           """.formatted (sDocument, sDocument, sType, sType);
  }

  @BeforeEach
  void setUp () throws IOException
  {
    m_aServer = HttpServer.create (new InetSocketAddress ("127.0.0.1", 0), 0);
    m_aServer.createContext ("/", this::_handleSMPRequest);
    m_aServer.start ();
    final SMPClient aSMPClient = new SMPClient (URI.create ("http://127.0.0.1:" + m_aServer.getAddress ().getPort ()));
    final var aPublisher = new ReceiverRegistration.Publisher (aSMPClient,
                                                               new BearerAuthClientCredentials ("smp-token"),
                                                               "https://ap.example/as4",
                                                               "Y2VydA==",
                                                               "https://ap.example/contact");
    m_aMVC = MockMvcBuilders.standaloneSetup (new ReceiverRegistrationController (new ReceiverRegistration (aPublisher)))
                           .addFilters (new ApiTokenFilter ())
                           .build ();
  }

  @AfterEach
  void tearDown ()
  {
    m_aServer.stop (0);
  }

  private void _handleSMPRequest (final HttpExchange aExchange) throws IOException
  {
    final String sMethod = aExchange.getRequestMethod ();
    final String sAuthorization = aExchange.getRequestHeaders ().getFirst ("Authorization");
    final String sRequest = new String (aExchange.getRequestBody ().readAllBytes (), StandardCharsets.UTF_8);
    String sResponse = null;
    int nStatus = 200;
    if ("GET".equals (sMethod))
    {
      sResponse = m_sGroup;
      if (sAuthorization != null)
        nStatus = 401;
      else if (sResponse == null)
        nStatus = 404;
    }
    else if (!"Bearer smp-token".equals (sAuthorization) || aExchange.getRequestHeaders ().containsKey ("X-Token"))
      nStatus = 401;
    else if ("DELETE".equals (sMethod))
    {
      if (!m_bIgnoreDelete)
      {
        m_sGroup = null;
        m_aMetadata.clear ();
      }
    }
    else if (aExchange.getRequestURI ().getRawPath ().contains ("/services/"))
    {
      if (m_bRejectSelfBilling && sRequest.contains ("selfbilling"))
      {
        nStatus = 500;
        sResponse = "private SMP diagnostics";
      }
      else
        m_aMetadata.put (aExchange.getRequestURI ().getRawPath (), sRequest);
    }
    else
      m_sGroup = sRequest;

    final byte [] aResponse = sResponse == null ? new byte [0] : sResponse.getBytes (StandardCharsets.UTF_8);
    aExchange.getResponseHeaders ().set ("Content-Type", "text/xml");
    aExchange.sendResponseHeaders (nStatus, aResponse.length == 0 ? -1 : aResponse.length);
    if (aResponse.length != 0)
      aExchange.getResponseBody ().write (aResponse);
    aExchange.close ();
  }

  private void _put (final String sProfiles, final int nStatus) throws Exception
  {
    _putBody ("{\"documentTypes\":[" + sProfiles + "]}", nStatus);
  }

  private void _putBody (final String sBody, final int nStatus) throws Exception
  {
    m_aMVC.perform (put (ENCODED_PATH).servletPath (ENCODED_PATH.getRawPath ())
                                   .header ("X-Token", AP_TOKEN)
                                   .contentType (MediaType.APPLICATION_JSON)
                                   .content (sBody))
          .andExpect (status ().is (nStatus))
          .andExpect (content ().string (""));
  }

  @Test
  void testPublishUsingAPSettingsAndRetry () throws Exception
  {
    try (final var aConfig = mockStatic (APCoreConfig.class))
    {
      aConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (AP_TOKEN);
      m_aMVC.perform (get (PATH).servletPath (PATH)).andExpect (status ().isUnauthorized ());
      m_aMVC.perform (put (PATH).servletPath (PATH)).andExpect (status ().isUnauthorized ());
      m_aMVC.perform (delete (PATH).servletPath (PATH)).andExpect (status ().isUnauthorized ());
      m_aMVC.perform (get (ENCODED_PATH).servletPath (ENCODED_PATH.getRawPath ()).header ("X-Token", AP_TOKEN)).andExpect (status ().isNoContent ());
      _put (PROFILES, 204);
      assertEquals (4, m_aMetadata.size ());
      assertTrue (m_aMetadata.values ()
                             .stream ()
                             .allMatch (sXML -> sXML.contains ("https://ap.example/as4") && sXML.contains ("Y2VydA==") &&
                                                sXML.contains ("peppol-transport-as4-v2_0")));
      assertEquals (2, m_aMetadata.values ().stream ().filter (s -> s.contains ("selfbilling:01:1.0")).count ());
      final var aPublished = Map.copyOf (m_aMetadata);
      _put (String.join (",", _profile ("CreditNote", "selfbilling"), _profile ("Invoice", "selfbilling"),
                       _profile ("CreditNote", "billing"), INVOICE), 204);
      _put (INVOICE, 409);
      assertEquals (aPublished, m_aMetadata);
      m_aMVC.perform (delete (ENCODED_PATH).servletPath (ENCODED_PATH.getRawPath ()).header ("X-Token", AP_TOKEN))
            .andExpect (status ().isNoContent ());
      m_aMVC.perform (delete (PATH).servletPath (PATH).header ("X-Token", AP_TOKEN)).andExpect (status ().isNoContent ());
      assertTrue (m_aMetadata.isEmpty ());
    }
  }

  @Test
  void testDisabledByDefaultAndRejectDevelopmentToken () throws Exception
  {
    final var aConfig = mock (IConfigWithFallback.class);
    try (final var aConfigProvider = mockStatic (APConfigProvider.class);
         final var aCoreConfig = mockStatic (APCoreConfig.class))
    {
      aConfigProvider.when (APConfigProvider::getConfig).thenReturn (aConfig);
      aCoreConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (StartupCheckApiToken.DEVELOPMENT_TOKEN);
      final var aMVC = MockMvcBuilders.standaloneSetup (new ReceiverRegistrationController (new ReceiverRegistration ())).build ();
      aMVC.perform (get (PATH)).andExpect (status ().isNotFound ());
      aMVC.perform (delete (PATH)).andExpect (status ().isNotFound ());
      aMVC.perform (put (PATH).contentType (MediaType.APPLICATION_JSON).content ("{\"documentTypes\":[]}"))
          .andExpect (status ().isNotFound ());
      when (aConfig.getAsString (APConfigurationProperties.PEPPOL_RECEIVER_REGISTRATION_SMP_TOKEN_FILE)).thenReturn ("/unused");
      aMVC.perform (get (PATH)).andExpect (status ().isServiceUnavailable ());
      assertNull (m_sGroup);
    }
  }

  @Test
  void testFailedFirstPublicationAndUnmanagedGroup () throws Exception
  {
    try (final var aConfig = mockStatic (APCoreConfig.class))
    {
      aConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (AP_TOKEN);
      m_bRejectSelfBilling = true;
      _put (PROFILES, 503);
      assertNull (m_sGroup);
      assertTrue (m_aMetadata.isEmpty ());
      m_sGroup = """
                 <smp:ServiceGroup xmlns:smp="http://busdox.org/serviceMetadata/publishing/1.0/" xmlns:id="http://busdox.org/transport/identifiers/1.0/">
                   <id:ParticipantIdentifier scheme="iso6523-actorid-upis">0208:0123456789</id:ParticipantIdentifier>
                   <smp:ServiceMetadataReferenceCollection/>
                 </smp:ServiceGroup>
                 """;
      final String sExternalGroup = m_sGroup;
      _put (INVOICE, 409);
      m_aMVC.perform (get (PATH).servletPath (PATH).header ("X-Token", AP_TOKEN)).andExpect (status ().isConflict ());
      m_aMVC.perform (delete (PATH).servletPath (PATH).header ("X-Token", AP_TOKEN)).andExpect (status ().isConflict ());
      assertEquals (sExternalGroup, m_sGroup);
    }
  }

  @Test
  void testInvalidProfilesAndUnexpectedFields () throws Exception
  {
    try (final var aConfig = mockStatic (APCoreConfig.class))
    {
      aConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (AP_TOKEN);
      _put (INVOICE.replace ("busdox-docid-qns::", ""), 400);
      _put (INVOICE + "," + INVOICE, 400);
      _put (INVOICE.replace ("{", "{\"as4Url\":\"https://external.example/as4\","), 400);
      _putBody ("{\"documentTypes\":[" + INVOICE + "],\"certificate\":\"external\"}", 400);
      assertNull (m_sGroup);
    }
  }

  @Test
  void testFailedRetryAndUnconfirmedWithdrawal () throws Exception
  {
    try (final var aConfig = mockStatic (APCoreConfig.class))
    {
      aConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (AP_TOKEN);
      _put (PROFILES, 204);
      final String sManagedGroup = m_sGroup;
      m_bRejectSelfBilling = true;
      _put (PROFILES, 503);
      assertEquals (sManagedGroup, m_sGroup);
      m_bRejectSelfBilling = false;
      _put (PROFILES, 204);
      m_bIgnoreDelete = true;
      m_aMVC.perform (delete (ENCODED_PATH).servletPath (ENCODED_PATH.getRawPath ()).header ("X-Token", AP_TOKEN))
            .andExpect (status ().isServiceUnavailable ());
      assertEquals (sManagedGroup, m_sGroup);
    }
  }

  @Test
  void testRejectPushForwarding () throws Exception
  {
    final var aConfig = mock (IConfigWithFallback.class);
    try (final var aConfigProvider = mockStatic (APConfigProvider.class);
         final var aCoreConfig = mockStatic (APCoreConfig.class);
         final var aCoreMetaManager = mockStatic (APCoreMetaManager.class))
    {
      when (aConfig.getAsString (APConfigurationProperties.PEPPOL_RECEIVER_REGISTRATION_SMP_TOKEN_FILE)).thenReturn ("/unused");
      aConfigProvider.when (APConfigProvider::getConfig).thenReturn (aConfig);
      aCoreConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn (AP_TOKEN);
      aCoreMetaManager.when (APCoreMetaManager::getForwardingMode).thenReturn (EForwardingMode.HTTP_POST_SYNC);
      final var aMVC = MockMvcBuilders.standaloneSetup (new ReceiverRegistrationController (new ReceiverRegistration ())).build ();
      aMVC.perform (get (PATH)).andExpect (status ().isServiceUnavailable ());
      assertNull (m_sGroup);
    }
  }
}
