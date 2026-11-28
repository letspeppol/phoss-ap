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
package com.helger.phoss.ap.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.HexFormat;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import com.helger.base.state.ETriState;
import com.helger.peppol.security.PeppolTrustedCA;
import com.helger.peppol.servicedomain.EPeppolNetwork;
import com.helger.phoss.ap.api.codelist.EReceiverCheckMode;
import com.helger.phoss.ap.api.config.APConfigurationProperties;
import com.helger.security.certificate.ECertificateCheckResult;
import com.helger.security.certificate.TrustedCAChecker;
import com.helger.security.revocation.ERevocationCheckMode;

/**
 * Select the same AP certificate policy at startup, on send and on receive. Without a configured
 * TEST loopback pin, the normal Peppol CA policy applies.
 */
public final class APCertificateTrust
{
  private APCertificateTrust ()
  {}

  /**
   * @param eStage
   *        The Peppol stage. May not be <code>null</code>.
   * @return The Peppol CA checker or an explicitly configured TEST loopback certificate checker.
   *         Never <code>null</code>.
   * @throws IllegalArgumentException
   *         If a pin is malformed or configured outside TEST loopback with SMP receiver checks.
   */
  @NonNull
  public static TrustedCAChecker createChecker (@NonNull final EPeppolNetwork eStage)
  {
    final String sPin = APCoreConfig.getOutboundDevLoopbackCertificateSha256 ();
    if (sPin == null)
      return eStage.isProduction () ? PeppolTrustedCA.peppolProductionAP () : PeppolTrustedCA.peppolTestAP ();

    final String sProperty = APConfigurationProperties.OUTBOUND_DEV_LOOPBACK_CERTIFICATE_SHA256;
    if (!eStage.isTest () || !APCoreConfig.isOutboundDevLoopbackEnabled () ||
        APCoreConfig.getReceiverCheckMode () != EReceiverCheckMode.SMP)
      throw new IllegalArgumentException (sProperty +
                                          " requires peppol.stage=test, outbound.dev-loopback.enabled=true" +
                                          " and peppol.receiver-check.mode=smp");

    final String sHex = sPin.trim ();
    if (!sHex.matches ("(?i)([0-9a-f]{64}|(?:[0-9a-f]{2}:){31}[0-9a-f]{2})"))
      throw new IllegalArgumentException (sProperty + " must contain a SHA-256 certificate fingerprint");

    return new PinnedCertificateChecker (HexFormat.of ().parseHex (sHex.replace (":", "")));
  }

  private static final class PinnedCertificateChecker extends TrustedCAChecker
  {
    private final byte [] m_aPin;

    // phase4 4.9.2 takes a TrustedCAChecker, not a certificate-policy interface.
    // Use no CA anchors: all checkCertificate overloads dispatch to the method below.
    @SuppressWarnings ("removal")
    PinnedCertificateChecker (@NonNull final byte [] aPin)
    {
      super ();
      m_aPin = aPin;
    }

    @Override
    @NonNull
    public ECertificateCheckResult checkCertificate (@Nullable final X509Certificate aCert,
                                                    @Nullable final OffsetDateTime aCheckDT,
                                                    @NonNull final ETriState eCacheRevocationCheckResult,
                                                    @Nullable final ERevocationCheckMode eCheckMode)
    {
      if (aCert == null)
        return ECertificateCheckResult.NO_CERTIFICATE_PROVIDED;

      try
      {
        final byte [] aFingerprint = MessageDigest.getInstance ("SHA-256").digest (aCert.getEncoded ());
        if (!MessageDigest.isEqual (m_aPin, aFingerprint))
          return ECertificateCheckResult.UNSUPPORTED_ISSUER;
        aCert.checkValidity (aCheckDT == null ? new Date () : Date.from (aCheckDT.toInstant ()));
        return ECertificateCheckResult.VALID;
      }
      catch (final CertificateEncodingException ex)
      {
        return ECertificateCheckResult.UNSUPPORTED_ISSUER;
      }
      catch (final CertificateExpiredException ex)
      {
        return ECertificateCheckResult.EXPIRED;
      }
      catch (final CertificateNotYetValidException ex)
      {
        return ECertificateCheckResult.NOT_YET_VALID;
      }
      catch (final NoSuchAlgorithmException ex)
      {
        throw new IllegalStateException ("SHA-256 must be available", ex);
      }
    }
  }
}
