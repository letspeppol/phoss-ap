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
package com.helger.phoss.ap.core.startup;

import static com.helger.phoss.ap.core.startup.StartupCheckTestHelper.assertErrors;
import static com.helger.phoss.ap.core.startup.StartupCheckTestHelper.assertOneWarning;
import static com.helger.phoss.ap.core.startup.StartupCheckTestHelper.createConfig;
import static com.helger.phoss.ap.core.startup.StartupCheckTestHelper.performCheck;

import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

import org.jspecify.annotations.NonNull;
import org.junit.Test;

import com.helger.phase4.crypto.AS4CryptoFactoryConfiguration;
import com.helger.phoss.ap.api.config.APConfigurationProperties;

/**
 * Test class for class {@link StartupCheckPeppolAPCertificate}.
 *
 * @author Philip Helger
 */
public final class StartupCheckPeppolAPCertificateTest
{
  @NonNull
  private static StartupCheckPeppolAPCertificate _createCheckWithKeyStore ()
  {
    // The certificate in this key store is not a Peppol AP certificate
    return new StartupCheckPeppolAPCertificate ( () -> new AS4CryptoFactoryConfiguration (createConfig (StartupCheckAS4KeyStoreTest.createKeyStoreConfig ())),
                                                OffsetDateTime::now);
  }

  @Test
  public void testNotAPeppolCertificate ()
  {
    final StartupCheckPeppolAPCertificate aCheck = _createCheckWithKeyStore ();
    assertErrors (aCheck, 1, performCheck (aCheck, Map.of (APConfigurationProperties.PEPPOL_STAGE, "test")));
    assertErrors (aCheck, 1, performCheck (aCheck, Map.of (APConfigurationProperties.PEPPOL_STAGE, "prod")));
  }

  @NonNull
  private static Map <String, String> _createPinnedConfig (@NonNull final X509Certificate aCert) throws Exception
  {
    final String sPin = HexFormat.ofDelimiter (":")
                                 .withUpperCase ()
                                 .formatHex (MessageDigest.getInstance ("SHA-256").digest (aCert.getEncoded ()));
    return new HashMap <> (Map.of (APConfigurationProperties.PEPPOL_STAGE,
                                  "test",
                                  APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_ENABLED,
                                  "true",
                                  APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256,
                                  sPin,
                                  APConfigurationProperties.PEPPOL_RECEIVER_CHECK_MODE,
                                  "smp"));
  }

  @Test
  public void testPinnedCertificateMatch () throws Exception
  {
    final AS4CryptoFactoryConfiguration aKeyStore = new AS4CryptoFactoryConfiguration (createConfig (StartupCheckAS4KeyStoreTest.createKeyStoreConfig ()));
    final X509Certificate aCert = (X509Certificate) aKeyStore.getPrivateKeyEntry ().getCertificate ();
    final OffsetDateTime aCertStart = aCert.getNotBefore ().toInstant ().atOffset (ZoneOffset.UTC);
    final StartupCheckPeppolAPCertificate aCheck = new StartupCheckPeppolAPCertificate ( () -> aKeyStore,
                                                                                      () -> aCertStart.plusSeconds (1));
    final Map <String, String> aConfig = _createPinnedConfig (aCert);
    assertErrors (aCheck, 0, performCheck (aCheck, aConfig));

    // Compact, lowercase fingerprints are accepted as well
    final String sPin = aConfig.get (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256);
    aConfig.put (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256,
                 sPin.replace (":", "").toLowerCase (Locale.ROOT));
    assertErrors (aCheck, 0, performCheck (aCheck, aConfig));
  }

  @Test
  public void testPinnedCertificateValidity () throws Exception
  {
    final AS4CryptoFactoryConfiguration aKeyStore = new AS4CryptoFactoryConfiguration (createConfig (StartupCheckAS4KeyStoreTest.createKeyStoreConfig ()));
    final X509Certificate aCert = (X509Certificate) aKeyStore.getPrivateKeyEntry ().getCertificate ();
    final Map <String, String> aConfig = _createPinnedConfig (aCert);
    final StartupCheckPeppolAPCertificate aExpiredCheck = new StartupCheckPeppolAPCertificate ( () -> aKeyStore,
                                                                                             () -> aCert.getNotAfter ().toInstant ().atOffset (ZoneOffset.UTC).plusSeconds (1));
    assertErrors (aExpiredCheck, 1, performCheck (aExpiredCheck, aConfig));
    final StartupCheckPeppolAPCertificate aNotYetValidCheck = new StartupCheckPeppolAPCertificate ( () -> aKeyStore,
                                                                                                 () -> aCert.getNotBefore ().toInstant ().atOffset (ZoneOffset.UTC).minusSeconds (1));
    assertErrors (aNotYetValidCheck, 1, performCheck (aNotYetValidCheck, aConfig));
  }

  @Test
  public void testPinnedCertificateMismatchOrMalformed () throws Exception
  {
    final AS4CryptoFactoryConfiguration aKeyStore = new AS4CryptoFactoryConfiguration (createConfig (StartupCheckAS4KeyStoreTest.createKeyStoreConfig ()));
    final X509Certificate aCert = (X509Certificate) aKeyStore.getPrivateKeyEntry ().getCertificate ();
    final OffsetDateTime aCertStart = aCert.getNotBefore ().toInstant ().atOffset (ZoneOffset.UTC);
    final StartupCheckPeppolAPCertificate aCheck = new StartupCheckPeppolAPCertificate ( () -> aKeyStore,
                                                                                      () -> aCertStart.plusSeconds (1));
    final Map <String, String> aConfig = _createPinnedConfig (aCert);
    aConfig.put (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256, "00".repeat (32));
    assertErrors (aCheck, 1, performCheck (aCheck, aConfig));
    aConfig.put (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256, "invalid");
    assertErrors (aCheck, 1, performCheck (aCheck, aConfig));
  }

  @Test
  public void testPinnedCertificateRequiresTestLoopbackAndSMP () throws Exception
  {
    final AS4CryptoFactoryConfiguration aKeyStore = new AS4CryptoFactoryConfiguration (createConfig (StartupCheckAS4KeyStoreTest.createKeyStoreConfig ()));
    final X509Certificate aCert = (X509Certificate) aKeyStore.getPrivateKeyEntry ().getCertificate ();
    final OffsetDateTime aCertStart = aCert.getNotBefore ().toInstant ().atOffset (ZoneOffset.UTC);
    final StartupCheckPeppolAPCertificate aCheck = new StartupCheckPeppolAPCertificate ( () -> aKeyStore,
                                                                                      () -> aCertStart.plusSeconds (1));
    final Map <String, String> aConfig = _createPinnedConfig (aCert);
    aConfig.put (APConfigurationProperties.PEPPOL_STAGE, "prod");
    assertErrors (aCheck, 1, performCheck (aCheck, aConfig));
    aConfig.put (APConfigurationProperties.PEPPOL_STAGE, "test");
    aConfig.put (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_ENABLED, "false");
    assertErrors (aCheck, 1, performCheck (aCheck, aConfig));
    aConfig.put (APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_ENABLED, "true");
    aConfig.put (APConfigurationProperties.PEPPOL_RECEIVER_CHECK_MODE, "none");
    assertErrors (aCheck, 1, performCheck (aCheck, aConfig));
  }

  @Test
  public void testSkipPropertyDowngradesToWarning ()
  {
    final String sOld = System.getProperty (StartupCheckPeppolAPCertificate.SYSTEM_PROPERTY_SKIP);
    try
    {
      System.setProperty (StartupCheckPeppolAPCertificate.SYSTEM_PROPERTY_SKIP, "true");
      final StartupCheckPeppolAPCertificate aCheck = _createCheckWithKeyStore ();
      assertOneWarning (aCheck, performCheck (aCheck, Map.of (APConfigurationProperties.PEPPOL_STAGE, "test")));
    }
    finally
    {
      if (sOld == null)
        System.clearProperty (StartupCheckPeppolAPCertificate.SYSTEM_PROPERTY_SKIP);
      else
        System.setProperty (StartupCheckPeppolAPCertificate.SYSTEM_PROPERTY_SKIP, sOld);
    }
  }

  @Test
  public void testNoPrivateKeyIsNotReportedTwice ()
  {
    // Reported by StartupCheckAS4KeyStore
    final StartupCheckPeppolAPCertificate aCheck = new StartupCheckPeppolAPCertificate ( () -> null,
                                                                                        OffsetDateTime::now);
    assertErrors (aCheck, 0, performCheck (aCheck, Map.of (APConfigurationProperties.PEPPOL_STAGE, "test")));
  }

  @Test
  public void testMissingStage ()
  {
    final StartupCheckPeppolAPCertificate aCheck = _createCheckWithKeyStore ();
    assertErrors (aCheck, 1, performCheck (aCheck, Map.of ()));
  }
}
