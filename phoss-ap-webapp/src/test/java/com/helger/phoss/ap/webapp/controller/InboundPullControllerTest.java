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

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.helger.base.state.ESuccess;
import com.helger.collection.commons.CommonsArrayList;
import com.helger.collection.commons.ICommonsList;
import com.helger.peppol.sbdh.EPeppolMLSType;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.phoss.ap.api.IInboundTransactionManager;
import com.helger.phoss.ap.api.codelist.EForwardingMode;
import com.helger.phoss.ap.api.codelist.EInboundStatus;
import com.helger.phoss.ap.api.codelist.EReportingStatus;
import com.helger.phoss.ap.api.dto.InboundPullPageResponse;
import com.helger.phoss.ap.api.mgr.IDocumentPayloadManager;
import com.helger.phoss.ap.api.model.IInboundTransaction;
import com.helger.phoss.ap.basic.APBasicMetaManager;
import com.helger.phoss.ap.core.APCoreConfig;
import com.helger.phoss.ap.core.APCoreMetaManager;
import com.helger.phoss.ap.core.inbound.InboundOrchestrator;
import com.helger.phoss.ap.db.APJdbcMetaManager;

/**
 * Test class for {@link InboundPullController}.
 */
final class InboundPullControllerTest
{
  private static final String TRANSACTION_ID_1 = "00000000-0000-4000-8000-000000000001";
  private static final String TRANSACTION_ID_2 = "00000000-0000-4000-8000-000000000002";
  private static final String RECEIVER_ID = "iso6523-actorid-upis::0208:1234567890";

  private final InboundPullController m_aController = new InboundPullController ();
  private IInboundTransactionManager m_aTxMgr;
  private MockedStatic <APCoreMetaManager> m_aMockCore;
  private MockedStatic <APJdbcMetaManager> m_aMockJdbc;
  private MockedStatic <APBasicMetaManager> m_aMockBasic;
  private MockedStatic <InboundOrchestrator> m_aMockOrchestrator;

  @BeforeEach
  void setUp ()
  {
    m_aMockCore = mockStatic (APCoreMetaManager.class);
    m_aMockJdbc = mockStatic (APJdbcMetaManager.class);
    m_aMockBasic = mockStatic (APBasicMetaManager.class);
    m_aMockOrchestrator = mockStatic (InboundOrchestrator.class);
    m_aMockBasic.when (APBasicMetaManager::getIdentifierFactory).thenReturn (PeppolIdentifierFactory.INSTANCE);
    m_aMockCore.when (APCoreMetaManager::getForwardingMode).thenReturn (EForwardingMode.PULL);
    m_aTxMgr = mock (IInboundTransactionManager.class);
    m_aMockJdbc.when (APJdbcMetaManager::getInboundTransactionMgr).thenReturn (m_aTxMgr);
  }

  @AfterEach
  void tearDown ()
  {
    m_aMockOrchestrator.close ();
    m_aMockBasic.close ();
    m_aMockJdbc.close ();
    m_aMockCore.close ();
  }

  @NonNull
  private static IInboundTransaction _mockInboundTx (@NonNull final String sID,
                                                     @NonNull final EInboundStatus eStatus)
  {
    final IInboundTransaction aTx = mock (IInboundTransaction.class);
    when (aTx.getID ()).thenReturn (sID);
    when (aTx.getStatus ()).thenReturn (eStatus);
    when (aTx.getReportingStatus ()).thenReturn (EReportingStatus.EXCLUDED);
    when (aTx.getMlsType ()).thenReturn (EPeppolMLSType.ALWAYS_SEND);
    when (aTx.getDocumentPath ()).thenReturn ("stored/original.sbd");
    return aTx;
  }

  @Test
  void testDisabledByDefault ()
  {
    m_aMockCore.when (APCoreMetaManager::getForwardingMode).thenReturn (EForwardingMode.HTTP_POST_ASYNC);
    assertEquals (HttpStatus.CONFLICT, m_aController.getPendingDeliveries (null, null, 100).getStatusCode ());
    assertEquals (HttpStatus.CONFLICT, m_aController.getPayload (TRANSACTION_ID_1).getStatusCode ());
    assertEquals (HttpStatus.CONFLICT, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
    verifyNoInteractions (m_aTxMgr);
    m_aMockOrchestrator.verifyNoInteractions ();
  }

  @Test
  void testInvalidPageSize ()
  {
    for (final int nLimit : new int [] { -1, 0, 501, Integer.MAX_VALUE })
      assertEquals (HttpStatus.BAD_REQUEST, m_aController.getPendingDeliveries (null, null, nLimit).getStatusCode ());
    verifyNoInteractions (m_aTxMgr);
  }

  @Test
  void testInvalidCursor ()
  {
    assertEquals (HttpStatus.BAD_REQUEST, m_aController.getPendingDeliveries ("bad", null, 1).getStatusCode ());
    verifyNoInteractions (m_aTxMgr);
  }

  @Test
  void testInvalidReceiverID ()
  {
    assertEquals (HttpStatus.BAD_REQUEST,
                  m_aController.getPendingDeliveries (null, "not-a-participant", 1).getStatusCode ());
    assertEquals (HttpStatus.BAD_REQUEST, m_aController.getPendingDeliveries (null, "a".repeat (513), 1).getStatusCode ());
    verifyNoInteractions (m_aTxMgr);
  }

  @Test
  void testInvalidTransactionID ()
  {
    assertEquals (HttpStatus.BAD_REQUEST, m_aController.getPayload ("../payload").getStatusCode ());
    assertEquals (HttpStatus.BAD_REQUEST, m_aController.acknowledgeDelivery ("not-an-id").getStatusCode ());
    verifyNoInteractions (m_aTxMgr);
  }

  @Test
  void testBoundedListAndExactRecipient ()
  {
    final ICommonsList <IInboundTransaction> aTxs = new CommonsArrayList <> (_mockInboundTx (TRANSACTION_ID_1,
                                                                                          EInboundStatus.FORWARDING),
                                                                          _mockInboundTx (TRANSACTION_ID_2,
                                                                                          EInboundStatus.FORWARDING));
    when (m_aTxMgr.getPendingPullDeliveries (null, RECEIVER_ID, 2)).thenReturn (aTxs);
    final InboundPullPageResponse aPage = m_aController.getPendingDeliveries (null, RECEIVER_ID, 1).getBody ();
    assertNotNull (aPage);
    assertEquals (1, aPage.getItems ().size ());
    assertEquals (TRANSACTION_ID_1, aPage.getItems ().getFirst ().getID ());
    assertEquals (TRANSACTION_ID_1, aPage.getNextCursor ());
    verify (m_aTxMgr).getPendingPullDeliveries (null, RECEIVER_ID, 2);
    m_aMockOrchestrator.verifyNoInteractions ();
    verify (m_aTxMgr, never ()).acknowledgePullDelivery (TRANSACTION_ID_1);
  }

  @Test
  void testLastPage ()
  {
    final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_2, EInboundStatus.FORWARDING);
    when (m_aTxMgr.getPendingPullDeliveries (TRANSACTION_ID_1, null, 101)).thenReturn (new CommonsArrayList <> (aTx));
    final InboundPullPageResponse aPage = m_aController.getPendingDeliveries (TRANSACTION_ID_1, null, 100).getBody ();
    assertNotNull (aPage);
    assertEquals (TRANSACTION_ID_2, aPage.getItems ().getFirst ().getID ());
    assertNull (aPage.getNextCursor ());
  }

  @Test
  void testEmptyPage ()
  {
    when (m_aTxMgr.getPendingPullDeliveries (TRANSACTION_ID_2, null, 101)).thenReturn (new CommonsArrayList <> ());
    final InboundPullPageResponse aPage = m_aController.getPendingDeliveries (TRANSACTION_ID_2, null, 100).getBody ();
    assertNotNull (aPage);
    assertEquals (0, aPage.getItems ().size ());
    assertNull (aPage.getNextCursor ());
  }

  @Test
  void testPayloadIsRepeatableAndNonConsuming () throws Exception
  {
    final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_1, EInboundStatus.FORWARDING);
    when (m_aTxMgr.getByIDIncludingArchive (TRANSACTION_ID_1)).thenReturn (aTx);
    final IDocumentPayloadManager aDocPayloadMgr = mock (IDocumentPayloadManager.class);
    m_aMockBasic.when (APBasicMetaManager::getDocPayloadMgr).thenReturn (aDocPayloadMgr);
    final byte [] aBytes = "original SBD bytes".getBytes (StandardCharsets.UTF_8);
    when (aDocPayloadMgr.readDocument ("stored/original.sbd")).thenReturn (aBytes);

    assertArrayEquals (aBytes, m_aController.getPayload (TRANSACTION_ID_1).getBody ());
    assertArrayEquals (aBytes, m_aController.getPayload (TRANSACTION_ID_1).getBody ());
    assertEquals ("no-store", m_aController.getPayload (TRANSACTION_ID_1).getHeaders ().getCacheControl ());
    verify (m_aTxMgr, never ()).updateStatus (TRANSACTION_ID_1, EInboundStatus.FORWARDED);
    m_aMockOrchestrator.verifyNoInteractions ();
  }

  @Test
  void testPayloadRejectsIneligibleStates ()
  {
    for (final EInboundStatus eStatus : EInboundStatus.values ())
    {
      if (eStatus != EInboundStatus.FORWARDING)
      {
        final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_1, eStatus);
        when (m_aTxMgr.getByIDIncludingArchive (TRANSACTION_ID_1)).thenReturn (aTx);
        assertEquals (HttpStatus.CONFLICT, m_aController.getPayload (TRANSACTION_ID_1).getStatusCode ());
      }
    }
  }

  @Test
  void testUnknownID ()
  {
    assertEquals (HttpStatus.NOT_FOUND, m_aController.getPayload (TRANSACTION_ID_1).getStatusCode ());
    assertEquals (HttpStatus.NOT_FOUND, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
  }

  @Test
  void testAckSuccessAndRetry ()
  {
    // Active and archived completed metadata have the same domain contract. Database archival is
    // exercised by JdbcManagerIntegrationTest.
    final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_1, EInboundStatus.FORWARDED);
    when (m_aTxMgr.getByIDIncludingArchive (TRANSACTION_ID_1)).thenReturn (aTx);
    m_aMockOrchestrator.when (() -> InboundOrchestrator.acknowledgePullDelivery (TRANSACTION_ID_1))
                       .thenReturn (ESuccess.SUCCESS, ESuccess.FAILURE);
    assertEquals (HttpStatus.OK, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
    assertEquals (HttpStatus.OK, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
  }

  @Test
  void testAckIneligibleStates ()
  {
    for (final EInboundStatus eStatus : EInboundStatus.values ())
    {
      if (eStatus != EInboundStatus.FORWARDED)
      {
        final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_1, eStatus);
        when (m_aTxMgr.getByIDIncludingArchive (TRANSACTION_ID_1)).thenReturn (aTx);
        assertEquals (HttpStatus.CONFLICT, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
      }
    }
  }

  @Test
  void testAckAlreadyForwarded ()
  {
    // Retained historical push deliveries also permit a no-op acknowledgement in pull mode.
    final IInboundTransaction aTx = _mockInboundTx (TRANSACTION_ID_1, EInboundStatus.FORWARDED);
    when (m_aTxMgr.getByIDIncludingArchive (TRANSACTION_ID_1)).thenReturn (aTx);
    assertEquals (HttpStatus.OK, m_aController.acknowledgeDelivery (TRANSACTION_ID_1).getStatusCode ());
  }

  @Test
  void testRouteMappingsAndExistingTokenFilter () throws Exception
  {
    when (m_aTxMgr.getPendingPullDeliveries (null, null, 101)).thenReturn (new CommonsArrayList <> ());
    try (final MockedStatic <APCoreConfig> aMockConfig = mockStatic (APCoreConfig.class))
    {
      aMockConfig.when (APCoreConfig::getPhase4ApiRequiredToken).thenReturn ("test-only-token");
      final MockMvc aMvc = MockMvcBuilders.standaloneSetup (m_aController).addFilters (new ApiTokenFilter ()).build ();
      for (final String sPath : List.of ("/api/inbound/pull", "/api/inbound/pull/" + TRANSACTION_ID_1 + "/payload"))
      {
        aMvc.perform (get (sPath).servletPath (sPath)).andExpect (status ().isUnauthorized ());
        aMvc.perform (get (sPath).servletPath (sPath).header ("X-Token", "wrong"))
            .andExpect (status ().isUnauthorized ());
      }

      final String sAckPath = "/api/inbound/pull/" + TRANSACTION_ID_1 + "/ack";
      aMvc.perform (post (sAckPath).servletPath (sAckPath)).andExpect (status ().isUnauthorized ());
      aMvc.perform (post (sAckPath).servletPath (sAckPath).header ("X-Token", "wrong"))
          .andExpect (status ().isUnauthorized ());
      aMvc.perform (get ("/api/inbound/pull").servletPath ("/api/inbound/pull").header ("X-Token", "test-only-token"))
          .andExpect (status ().isOk ())
          .andExpect (jsonPath ("$.items").isEmpty ())
          .andExpect (jsonPath ("$.nextCursor").value (nullValue ()));
      aMvc.perform (get ("/api/inbound/pull").servletPath ("/api/inbound/pull")
                                            .header ("X-Token", "test-only-token")
                                            .param ("limit", "NaN"))
          .andExpect (status ().isBadRequest ());
    }
  }

  @Test
  void testPageJsonProperties () throws Exception
  {
    final ICommonsList <IInboundTransaction> aTxs = new CommonsArrayList <> (_mockInboundTx (TRANSACTION_ID_1,
                                                                                          EInboundStatus.FORWARDING),
                                                                          _mockInboundTx (TRANSACTION_ID_2,
                                                                                          EInboundStatus.FORWARDING));
    when (m_aTxMgr.getPendingPullDeliveries (null, null, 2)).thenReturn (aTxs);
    final MockMvc aMvc = MockMvcBuilders.standaloneSetup (m_aController).build ();
    aMvc.perform (get ("/api/inbound/pull").param ("limit", "1"))
        .andExpect (status ().isOk ())
        .andExpect (jsonPath ("$.items.length()").value (1))
        .andExpect (jsonPath ("$.items[0].ID").value (TRANSACTION_ID_1))
        .andExpect (jsonPath ("$.nextCursor").value (TRANSACTION_ID_1));
  }
}
