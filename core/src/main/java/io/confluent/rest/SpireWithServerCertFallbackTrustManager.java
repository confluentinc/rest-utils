/*
 * Copyright 2026 Confluent Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.confluent.rest;

import io.spiffe.svid.x509svid.X509Svid;
import io.spiffe.workloadapi.X509Source;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import org.apache.kafka.common.metrics.Metrics;
import org.apache.kafka.common.metrics.Sensor;
import org.apache.kafka.common.metrics.stats.CumulativeCount;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server-side trust manager that validates a client certificate in up to two steps, in order:
 *
 * <ol>
 *   <li>SPIRE: delegated to {@link SpireSpiffeAllowlistTrustManager} (chain to the SPIRE bundle,
 *       then the optional SPIFFE ID allowlist, with its metrics).</li>
 *   <li>Server cert as client auth: some certificate in the chain has a DNS SAN ending with one
 *       of the configured suffixes, and the chain validates as a server certificate against the
 *       JVM default truststore. This accepts certificates that lack the clientAuth EKU.</li>
 * </ol>
 *
 * <p>The certificate is rejected if no enabled step accepts it. If SPIRE is unavailable at
 * handshake time, the SPIRE step fails and step 2 still runs.
 *
 * <p>Step 1 metrics come from {@link SpireSpiffeAllowlistTrustManager}. This class adds step 2
 * metrics in the same group, so a SPIRE failure can be told apart from a rejected handshake.
 */
final class SpireWithServerCertFallbackTrustManager extends X509ExtendedTrustManager {

  private static final Logger log =
      LoggerFactory.getLogger(SpireWithServerCertFallbackTrustManager.class);
  // index for DNS is 2 as per X509Certificate.getSubjectAlternativeNames javadocs
  private static final Integer DNS = 2;

  private static final String METRIC_GROUP = "spire";
  private static final String SERVER_CERT_VALIDATION_SUCCESS_TOTAL =
      "server-cert-validation-success-total";
  private static final String SERVER_CERT_VALIDATION_FAILURE_TOTAL =
      "server-cert-validation-failure-total";

  // null when no X509Source was provided
  private final X509ExtendedTrustManager spireTrustManager;
  private final X509Source x509Source;
  private final X509ExtendedTrustManager defaultTrustManager;
  private final boolean serverCertFallbackEnabled;
  private final List<String> serverCertSanSuffixes;
  private final List<String> advertisedIssuerPatterns;
  private final Supplier<Metrics> metricsSupplier;
  private final Supplier<Map<String, String>> metricsTagsSupplier;

  // Sensors are created lazily on first successful metrics resolution.
  private volatile boolean sensorsInitialized;
  private Sensor serverCertValidationSuccessSensor;
  private Sensor serverCertValidationFailureSensor;

  SpireWithServerCertFallbackTrustManager(
      X509ExtendedTrustManager spireTrustManager,
      X509Source x509Source,
      boolean serverCertFallbackEnabled,
      List<String> serverCertSanSuffixes,
      List<String> advertisedIssuerPatterns,
      Supplier<Metrics> metricsSupplier,
      Supplier<Map<String, String>> metricsTagsSupplier) {
    this.spireTrustManager = spireTrustManager;
    this.x509Source = x509Source;
    this.defaultTrustManager = createDefaultTrustManager();
    this.serverCertFallbackEnabled = serverCertFallbackEnabled;
    this.serverCertSanSuffixes = List.copyOf(serverCertSanSuffixes);
    this.advertisedIssuerPatterns = List.copyOf(advertisedIssuerPatterns);
    this.metricsSupplier = metricsSupplier;
    this.metricsTagsSupplier = metricsTagsSupplier;
  }

  // Same as the broker: the JVM default algorithm and truststore.
  private static X509ExtendedTrustManager createDefaultTrustManager() {
    try {
      TrustManagerFactory tmf =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      tmf.init((KeyStore) null);
      for (TrustManager tm : tmf.getTrustManagers()) {
        if (tm instanceof X509ExtendedTrustManager) {
          return (X509ExtendedTrustManager) tm;
        }
      }
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Failed to create the default trust manager", e);
    }
    throw new IllegalStateException("No X509ExtendedTrustManager in the default trust managers");
  }

  // ---------------------------------------------------------------------------
  // Client-certificate checks. Jetty server-side TLS uses the SSLEngine overload.
  // ---------------------------------------------------------------------------

  @Override
  public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
      throws CertificateException {
    validate(chain, "ssl engine connection",
        () -> spireTrustManager.checkClientTrusted(chain, authType, engine),
        () -> defaultTrustManager.checkServerTrusted(chain, authType, engine));
  }

  @Override
  public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
      throws CertificateException {
    validate(chain, "socket connection",
        () -> spireTrustManager.checkClientTrusted(chain, authType, socket),
        () -> defaultTrustManager.checkServerTrusted(chain, authType, socket));
  }

  @Override
  public void checkClientTrusted(X509Certificate[] chain, String authType)
      throws CertificateException {
    validate(chain, "connection",
        () -> spireTrustManager.checkClientTrusted(chain, authType),
        () -> defaultTrustManager.checkServerTrusted(chain, authType));
  }

  private void validate(X509Certificate[] chain, String connectionType, Check spireCheck,
      Check serverCertCheck) throws CertificateException {
    if (spireTrustManager != null) {
      try {
        spireCheck.run();
        log.debug("Client certificate validated successfully via SPIRE for {}", connectionType);
        return;
      } catch (CertificateException | RuntimeException e) {
        // The failure reason is logged by SpireSpiffeAllowlistTrustManager. A RuntimeException
        // means the SPIRE X509Source is not available yet; fall back like the broker.
      }
    }
    if (serverCertFallbackEnabled) {
      try {
        log.debug("Starting validate cert via server cert as client auth for {}", connectionType);
        if (log.isDebugEnabled()) {
          log.debug("Printing server cert as client auth ({}): {}", connectionType,
              Arrays.toString(chain));
        }
        verifyServerCertSan(chain);
        serverCertCheck.run();
        log.debug("Client certificate validated successfully server cert as client auth for {}",
            connectionType);
        record(() -> serverCertValidationSuccessSensor);
        return;
      } catch (CertificateException e) {
        log.error("Failed to validate server cert as client auth for {}: {}", connectionType,
            e.getMessage(), e);
        record(() -> serverCertValidationFailureSensor);
      }
    }
    throw new CertificateException("Client certificate rejected: no validation step accepted it");
  }

  @FunctionalInterface
  private interface Check {
    void run() throws CertificateException;
  }

  // ---------------------------------------------------------------------------
  // Server-certificate checks. Not expected on a server-side listener; delegate unchanged.
  // ---------------------------------------------------------------------------

  @Override
  public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
      throws CertificateException {
    defaultTrustManager.checkServerTrusted(chain, authType, engine);
  }

  @Override
  public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
      throws CertificateException {
    defaultTrustManager.checkServerTrusted(chain, authType, socket);
  }

  @Override
  public void checkServerTrusted(X509Certificate[] chain, String authType)
      throws CertificateException {
    defaultTrustManager.checkServerTrusted(chain, authType);
  }

  /**
   * CAs advertised in the CertificateRequest: the JVM default CAs matching the configured issuer
   * patterns (when the fallback is enabled), plus the SPIRE CA (when the SPIRE step is enabled).
   */
  @Override
  public X509Certificate[] getAcceptedIssuers() {
    List<X509Certificate> issuers = new ArrayList<>();
    if (serverCertFallbackEnabled) {
      for (X509Certificate cert : defaultTrustManager.getAcceptedIssuers()) {
        String subjectDn = cert.getSubjectX500Principal().getName();
        if (advertisedIssuerPatterns.stream().anyMatch(subjectDn::contains)) {
          issuers.add(cert);
        }
      }
    }
    if (spireTrustManager != null) {
      X509Certificate spireCa = spireCa();
      if (spireCa != null) {
        issuers.add(spireCa);
      }
    }
    return issuers.toArray(new X509Certificate[0]);
  }

  private X509Certificate spireCa() {
    try {
      X509Svid svid = x509Source.getX509Svid();
      List<X509Certificate> chain = svid == null ? null : svid.getChain();
      // Chain order: [leaf, intermediate..., root]
      return chain == null || chain.isEmpty() ? null : chain.get(chain.size() - 1);
    } catch (RuntimeException e) {
      log.debug("SPIRE CA not available yet: {}", e.getMessage());
      return null;
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  // Same as the broker: any certificate in the chain may carry the DNS SAN.
  private void verifyServerCertSan(X509Certificate[] chain) throws CertificateException {
    if (chain != null) {
      for (X509Certificate cert : chain) {
        if (hasAllowedDnsSan(cert)) {
          return;
        }
      }
    }
    throw new CertificateException("A trusted client certificate not found");
  }

  private boolean hasAllowedDnsSan(X509Certificate cert) {
    Collection<List<?>> altNames;
    try {
      altNames = cert.getSubjectAlternativeNames();
    } catch (CertificateParsingException e) {
      log.trace("Ignoring certificate parsing exception", e);
      return false;
    }
    if (altNames == null) {
      return false;
    }
    for (List<?> altName : altNames) {
      if (altName.size() >= 2 && DNS.equals(altName.get(0))
          && altName.get(1) instanceof String) {
        String host = ((String) altName.get(1)).toLowerCase(Locale.ROOT);
        if (serverCertSanSuffixes.stream().anyMatch(host::endsWith)) {
          return true;
        }
      }
    }
    return false;
  }

  // ---------------------------------------------------------------------------
  // Metrics, same pattern as SpireSpiffeAllowlistTrustManager
  // ---------------------------------------------------------------------------

  private void record(Supplier<Sensor> sensorRef) {
    ensureSensors();
    Sensor sensor = sensorRef.get();
    if (sensor != null) {
      sensor.record();
    }
  }

  private void ensureSensors() {
    if (sensorsInitialized || metricsSupplier == null) {
      return;
    }
    Metrics metrics = metricsSupplier.get();
    if (metrics == null) {
      return; // not available yet; retry on the next handshake
    }
    synchronized (this) {
      if (sensorsInitialized) {
        return;
      }
      Map<String, String> resolvedTags =
          metricsTagsSupplier != null ? metricsTagsSupplier.get() : null;
      Map<String, String> tags = resolvedTags != null ? resolvedTags : Map.of();
      serverCertValidationSuccessSensor =
          counter(metrics, SERVER_CERT_VALIDATION_SUCCESS_TOTAL, tags);
      serverCertValidationFailureSensor =
          counter(metrics, SERVER_CERT_VALIDATION_FAILURE_TOTAL, tags);
      sensorsInitialized = true;
    }
  }

  private static Sensor counter(Metrics metrics, String name, Map<String, String> tags) {
    Sensor sensor = metrics.sensor(name);
    sensor.add(metrics.metricName(name, METRIC_GROUP,
        "Server-cert-as-client-auth validation counter for a REST listener", tags),
        new CumulativeCount());
    return sensor;
  }
}
