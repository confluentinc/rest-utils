/*
 * Copyright 2014 Confluent Inc.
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

import static com.google.common.collect.ImmutableMap.toImmutableMap;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static java.util.Collections.unmodifiableList;
import static org.apache.kafka.clients.CommonClientConfigs.METRICS_CONTEXT_PREFIX;

import io.confluent.rest.extension.ResourceExtension;
import io.confluent.rest.metrics.RestMetricsContext;
import io.confluent.rest.ratelimit.NetworkTrafficRateLimitBackend;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriBuilderException;
import org.apache.kafka.common.config.AbstractConfig;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.common.config.ConfigDef.Type;
import org.apache.kafka.common.config.ConfigDef.Importance;
import org.apache.kafka.common.utils.Time;

public class RestConfig extends AbstractConfig {

  private final RestMetricsContext metricsContext;

  public static final String METRICS_REPORTER_CONFIG_PREFIX = "metric.reporters.";

  public static final String DEBUG_CONFIG = "debug";
  protected static final String DEBUG_CONFIG_DOC =
      "Boolean indicating whether extra debugging information is generated in some "
      + "error response entities.";
  protected static final boolean DEBUG_CONFIG_DEFAULT = false;

  @Deprecated
  public static final String PORT_CONFIG = "port";
  protected static final String PORT_CONFIG_DOC =
      "DEPRECATED: port to listen on for new HTTP connections. Use listeners instead.";
  protected static final int PORT_CONFIG_DEFAULT = 8080;

  public static final String LISTENERS_CONFIG = "listeners";
  protected static final String LISTENERS_DOC =
      "Comma separated list of listeners in the form NAME://HOST:PORT. For example: "
      + "\"https://myhost:8080,INTERNAL://0.0.0.0:8081\". If name is not a supported protocol "
      + "(http or https), this must be specified via the listener.protocol.map property. "
      + "NAME is case insensitive.";
  protected static final String LISTENERS_DEFAULT = "";

  public static final String LISTENER_PROTOCOL_MAP_CONFIG =
      "listener.protocol.map";
  protected static final String LISTENER_PROTOCOL_MAP_DOC =
      "Map between listener names (case insensitive) and URI scheme (http or https) specified "
      + "as a comma separated list of NAME:SCHEME. For example: INTERNAL:http,EXTERNAL:https.";
  protected static final String LISTENER_PROTOCOL_MAP_DEFAULT = "";

  public static final String RESPONSE_MEDIATYPE_PREFERRED_CONFIG = "response.mediatype.preferred";
  protected static final String RESPONSE_MEDIATYPE_PREFERRED_CONFIG_DOC =
      "An ordered list of the server's preferred media types used for responses, "
      + "from most preferred to least.";
  protected static final String RESPONSE_MEDIATYPE_PREFERRED_CONFIG_DEFAULT = "application/json";

  public static final String RESPONSE_MEDIATYPE_DEFAULT_CONFIG = "response.mediatype.default";
  protected static final String RESPONSE_MEDIATYPE_DEFAULT_CONFIG_DOC =
      "The default response media type that should be used if no specify types are requested in "
      + "an Accept header.";
  protected static final String RESPONSE_MEDIATYPE_DEFAULT_CONFIG_DEFAULT = "application/json";

  public static final String SHUTDOWN_GRACEFUL_MS_CONFIG = "shutdown.graceful.ms";
  protected static final String SHUTDOWN_GRACEFUL_MS_DOC =
      "Amount of time to wait after a shutdown request for outstanding requests to complete.";
  // When using Jetty 9, the value was 1000, causing tests
  // to fail due to timeout when stopping the server.
  // For Jetty 12, bumping the timeout to 5000 allowed the tests to pass.
  protected static final String SHUTDOWN_GRACEFUL_MS_DEFAULT = "5000";

  public static final String ACCESS_CONTROL_ALLOW_ORIGIN_CONFIG = "access.control.allow.origin";
  protected static final String ACCESS_CONTROL_ALLOW_ORIGIN_DOC =
      "Set value for Jetty Access-Control-Allow-Origin header";
  protected static final String ACCESS_CONTROL_ALLOW_ORIGIN_DEFAULT = "";

  public static final String ACCESS_CONTROL_SKIP_OPTIONS = "access.control.skip.options";
  protected static final String ACCESS_CONTROL_SKIP_OPTIONS_DOC =
          "Whether to skip authentication for OPTIONS requests";
  protected static final boolean ACCESS_CONTROL_SKIP_OPTIONS_DEFAULT = true;

  public static final String REJECT_OPTIONS_REQUEST = "reject.options.request";
  protected static final String REJECT_OPTIONS_REQUEST_DOC =
      "Whether to reject OPTIONS requests";
  protected static final boolean REJECT_OPTIONS_REQUEST_DEFAULT = false;


  public static final String ACCESS_CONTROL_ALLOW_METHODS = "access.control.allow.methods";
  protected static final String ACCESS_CONTROL_ALLOW_METHODS_DOC =
      "Set value to Jetty Access-Control-Allow-Origin header for specified methods";
  protected static final String ACCESS_CONTROL_ALLOW_METHODS_DEFAULT = "";

  public static final String ACCESS_CONTROL_ALLOW_HEADERS = "access.control.allow.headers";
  protected static final String ACCESS_CONTROL_ALLOW_HEADERS_DOC =
      "Set value to Jetty Access-Control-Allow-Headers header for specified headers. "
      + "Leave blank to use Jetty's default.";
  protected static final String ACCESS_CONTROL_ALLOW_HEADERS_DEFAULT = "";

  public static final String ACCESS_CONTROL_EXPOSE_HEADERS = "access.control.expose.headers";
  protected static final String ACCESS_CONTROL_EXPOSE_HEADERS_DOC =
      "set value to Jetty Access-Control-Expose-Headers header for specified headers. "
      + "Leave blank to use Jetty's default.";
  protected static final String ACCESS_CONTROL_EXPOSE_HEADERS_DEFAULT = "";

  public static final String NOSNIFF_PROTECTION_ENABLED = "nosniff.prevention.enable";
  public static final boolean NOSNIFF_PROTECTION_ENABLED_DEFAULT = false;
  protected static final String NOSNIFF_PROTECTION_ENABLED_DOC =
      "Enable response to request be blocked due to nosniff. The header allows you to avoid "
      + "MIME type sniffing by saying that the MIME types are deliberately configured.";

  public static final String HSTS_HEADER_ENABLE_CONFIG = "hsts.header.enable";
  public static final boolean HSTS_HEADER_ENABLE_DEFAULT = false;
  protected static final String HSTS_HEADER_ENABLE_DOC =
      "Enable HTTP Strict-Transport-Security (HSTS) response header. The header informs that "
      + "the site should only be accessed using HTTPS, and that any future attempts to access "
      + "it using HTTP should automatically be converted to HTTPS. Defaults to false.";

  public static final String REQUEST_LOGGER_NAME_CONFIG = "request.logger.name";
  protected static final String REQUEST_LOGGER_NAME_DOC =
      "Name of the SLF4J logger to write the NCSA Common Log Format request log.";
  protected static final String REQUEST_LOGGER_NAME_DEFAULT = "io.confluent.rest-utils.requests";

  public static final String METRICS_JMX_PREFIX_CONFIG = "metrics.jmx.prefix";
  protected static final String METRICS_JMX_PREFIX_DOC =
      "Prefix to apply to metric names for the default JMX reporter.";
  protected static final String METRICS_JMX_PREFIX_DEFAULT = "rest-utils";

  public static final String METRICS_SAMPLE_WINDOW_MS_CONFIG = "metrics.sample.window.ms";
  protected static final String METRICS_SAMPLE_WINDOW_MS_DOC =
      "The metrics system maintains a configurable number of samples over a fixed window size. "
      + "This configuration controls the size of the window. For example we might maintain two "
      + "samples each measured over a 30 second period. When a window expires we erase and "
      + "overwrite the oldest window.";
  protected static final long METRICS_SAMPLE_WINDOW_MS_DEFAULT = 30000;

  public static final String METRICS_NUM_SAMPLES_CONFIG = "metrics.num.samples";
  protected static final String METRICS_NUM_SAMPLES_DOC =
      "The number of samples maintained to compute metrics.";
  protected static final int METRICS_NUM_SAMPLES_DEFAULT = 2;

  public static final String METRICS_REPORTER_CLASSES_CONFIG = "metric.reporters";
  protected static final String METRICS_REPORTER_CLASSES_DOC =
      "A list of classes to use as metrics reporters. Implementing the "
      + "<code>MetricReporter</code> interface allows plugging in classes that will be notified "
      + "of new metric creation. The JmxReporter is always included to register JMX statistics.";
  protected static final String METRICS_REPORTER_CLASSES_DEFAULT = "";

  public static final String METRICS_TAGS_CONFIG = "metrics.tag.map";
  protected static final String METRICS_TAGS_DOC =
      "A comma separated list of metrics tag entries of the form <tag_name>:<tag_value>. This can"
      + " be used to specify additional tags during deployment like data center, instance "
      + "details, etc.";
  protected static final String METRICS_TAGS_DEFAULT = "";
  public static final String METRICS_LATENCY_SLO_SLA_ENABLE_CONFIG =
      "metrics.latency.slo.sla.enable";
  protected static final String METRICS_LATENCY_SLO_SLA_ENABLE_DOC = "Whether to enable metrics"
      + " about the count of requests that meet or violate latency SLO/SLA"
      + " in the Performance annotation";
  protected static final boolean METRICS_LATENCY_SLO_SLA_ENABLE_DEFAULT = false;
  public static final String METRICS_LATENCY_SLO_MS_CONFIG = "metrics.latency.slo.ms";
  protected static final String METRICS_LATENCY_SLO_MS_DOC = "The threshold (in ms) of whether"
      + " request latency meets or violates SLO";
  protected static final long METRICS_LATENCY_SLO_MS_DEFAULT = 5;
  public static final String METRICS_LATENCY_SLA_MS_CONFIG = "metrics.latency.sla.ms";
  protected static final String METRICS_LATENCY_SLA_MS_DOC = "The threshold (in ms) of whether"
      + " request latency meets or violates SLA";
  protected static final long METRICS_LATENCY_SLA_MS_DEFAULT = 50;
  public static final String PERCENTILE_MAX_LATENCY_MS_CONFIG = "percentile.max.latency.ms";
  protected static final String PERCENTILE_MAX_LATENCY_MS_DOC = "The threshold (in ms) of"
          + " percentile maximum latency";
  protected static final double PERCENTILE_MAX_LATENCY_MS_DEFAULT = 10000;
  public static final String METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_CONFIG =
      "metrics.global.stats.request.tags.enable";
  protected static final String METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_DOC = "Whether to use "
      + " runtime request tags in global stats.";
  protected static final boolean METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_DEFAULT = false;

  public static final String SSL_SPIRE_ENABLED_CONFIG = "ssl.spire.enabled";
  public static final String SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG =
      "ssl.spire.trust.only.enabled";
  public static final String SSL_SPIRE_ENABLED_DOC =
      "Whether to enable SPIRE SSL. By default, SPIRE provides both the KeyManager "
      + "(cert/key) and the TrustManager (peer-verification bundle), so all configured "
      + "ssl.keystore.* and ssl.truststore.* settings are ignored. To keep using the "
      + "configured keystore for the server cert/key while sourcing only the TrustManager "
      + "from SPIRE, also enable " + SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG + ".";
  protected static final  boolean SSL_SPIRE_ENABLED_DEFAULT = false;
  public static final String SSL_SPIRE_TRUST_ONLY_ENABLED_DOC =
      "Sub-case of " + SSL_SPIRE_ENABLED_CONFIG + ". When true, SPIRE is used only to "
      + "source the TrustManager (peer-verification bundle); the server's KeyManager "
      + "(cert/key) is still loaded from the configured keystore. The configured "
      + "ssl.keystore.* settings are honored while ssl.truststore.* settings are "
      + "ignored. Has no effect unless " + SSL_SPIRE_ENABLED_CONFIG + " is also true.";
  protected static final boolean SSL_SPIRE_TRUST_ONLY_ENABLED_DEFAULT = false;
  public static final String SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_CONFIG =
      "ssl.spire.accepted.spiffe.id.patterns";
  public static final String SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_DOC =
      "Comma-separated regex allowlist matched (full match) against a client's spiffe:// SVID URI "
      + "on a SPIRE-enabled listener. Empty (the default) means any SVID that chains to the SPIRE "
      + "bundle is accepted; when non-empty, the SVID must additionally match one of these "
      + "patterns or the handshake is rejected. Has no effect unless " + SSL_SPIRE_ENABLED_CONFIG
      + " is also true.";
  protected static final List<String> SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_DEFAULT =
      java.util.Collections.emptyList();
  public static final String SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_CONFIG =
      "ssl.spire.serverside.validation.enabled";
  public static final String SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_DOC =
      "When " + SSL_SPIRE_ENABLED_CONFIG + " is true, validate client certificates with SPIRE "
      + "and the optional server-cert fallback, while the server keeps presenting the "
      + "certificate from the configured keystore. A client certificate is accepted if it is a "
      + "valid SPIFFE SVID chaining to the SPIRE bundle (and, if "
      + SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_CONFIG + " is set, its SPIFFE ID matches it), or "
      + "if it passes the server-cert fallback (see "
      + RestConfig.SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG
      + "). Cannot be combined with "
      + SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG + ".";
  protected static final boolean SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_DEFAULT = false;
  public static final String SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG =
      "ssl.mtls.use.server.cert.for.client.auth.serverside.enabled";
  public static final String SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_DOC =
      "Enables server certificate for client authentication on server-side (accepting mTLS "
      + "connections). When true, the server will accept peer server certificates as valid "
      + "client certificates if SPIRE validation fails: some certificate in the chain must have "
      + "a DNS SAN ending with one of " + RestConfig.SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG
      + " and not be listed in " + RestConfig.SSL_SECURITY_REVOKED_CERTIFICATE_IDS_CONFIG
      + ", and the chain must validate as a server certificate against the configured "
      + "truststore, or the JVM default truststore if none is configured. Has no effect unless "
      + SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_CONFIG + " is true.";
  protected static final boolean
      SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_DEFAULT = false;
  public static final String SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG =
      "ssl.mtls.server.cert.san.suffixes";
  public static final String SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_DOC =
      "DNS SAN suffixes accepted by the server-cert fallback. Any certificate in the chain "
      + "may match. Required when "
      + SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG + " is true.";
  protected static final List<String> SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_DEFAULT =
      java.util.Collections.emptyList();
  public static final String SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_CONFIG =
      "ssl.mtls.advertised.issuer.patterns";
  public static final String SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_DOC =
      "Substrings matched against the subject of the truststore's CAs (the configured "
      + "truststore, or the JVM default truststore if none is configured). Matching CAs "
      + "are advertised in the CertificateRequest when the server-cert fallback is enabled. "
      + "Defaults to the Let's Encrypt (ISRG) roots. "
      + "Empty means no truststore CA is advertised.";
  protected static final List<String> SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_DEFAULT =
      List.of("ISRG", "Internet Security Research Group");
  public static final String SSL_SECURITY_REVOKED_CERTIFICATE_IDS_CONFIG =
      "ssl.security.revoked.certificate.ids";
  public static final String SSL_SECURITY_REVOKED_CERTIFICATE_IDS_DOC =
      "JSON configuration for revoked certificate ids, this is used to block mTLS authentication "
      + "of revoked certificates. The format of property is "
      + "[{\"issuer\":\"CN=R3,O=Let's Encrypt,C=US\","
      + "\"serial_numbers\":[\"b5f6f3b84479c5e8\",\"618f7a9150bfb1bb\"]}] and the issuer is in "
      + "RFC 2253 format. The serial_numbers is a list of hex encoded serial numbers without the "
      + "colon.";
  protected static final String SSL_SECURITY_REVOKED_CERTIFICATE_IDS_DEFAULT = "";
  public static final String SSL_KEYSTORE_RELOAD_CONFIG = "ssl.keystore.reload";
  protected static final String SSL_KEYSTORE_RELOAD_DOC =
      "Enable auto reload of ssl keystore";
  protected static final boolean SSL_KEYSTORE_RELOAD_DEFAULT = false;
  public static final String SSL_KEYSTORE_LOCATION_CONFIG = "ssl.keystore.location";
  protected static final String SSL_KEYSTORE_LOCATION_DOC =
      "Location of the keystore file to use for SSL. This is required for HTTPS.";
  protected static final String SSL_KEYSTORE_LOCATION_DEFAULT = "";
  public static final String SSL_KEYSTORE_WATCH_LOCATION_CONFIG = "ssl.keystore.watch.location";
  protected static final String SSL_KEYSTORE_WATCH_LOCATION_DOC =
      "Location to watch keystore file change if it is different from keystore location ";
  protected static final String SSL_KEYSTORE_WATCH_LOCATION_DEFAULT = "";
  public static final String SSL_KEYSTORE_PASSWORD_CONFIG = "ssl.keystore.password";
  protected static final String SSL_KEYSTORE_PASSWORD_DOC =
      "The store password for the keystore file.";
  protected static final String SSL_KEYSTORE_PASSWORD_DEFAULT = "";
  public static final String SSL_KEY_PASSWORD_CONFIG = "ssl.key.password";
  protected static final String SSL_KEY_PASSWORD_DOC =
      "The password of the private key in the keystore file.";
  protected static final String SSL_KEY_PASSWORD_DEFAULT = "";
  public static final String SSL_KEYSTORE_TYPE_CONFIG = "ssl.keystore.type";
  protected static final String SSL_KEYSTORE_TYPE_DOC =
      "The type of keystore file.";
  protected static final String SSL_KEYSTORE_TYPE_DEFAULT = "JKS";
  public static final String SSL_KEYMANAGER_ALGORITHM_CONFIG = "ssl.keymanager.algorithm";
  protected static final String SSL_KEYMANAGER_ALGORITHM_DOC =
      "The algorithm used by the key manager factory for SSL connections. "
      + "Leave blank to use Jetty's default.";
  protected static final String SSL_KEYMANAGER_ALGORITHM_DEFAULT = "";
  public static final String SSL_TRUSTSTORE_LOCATION_CONFIG = "ssl.truststore.location";
  protected static final String SSL_TRUSTSTORE_LOCATION_DOC =
      "Location of the trust store. Required only to authenticate HTTPS clients.";
  protected static final String SSL_TRUSTSTORE_LOCATION_DEFAULT = "";
  public static final String SSL_TRUSTSTORE_PASSWORD_CONFIG = "ssl.truststore.password";
  protected static final String SSL_TRUSTSTORE_PASSWORD_DOC =
      "The store password for the trust store file.";
  protected static final String SSL_TRUSTSTORE_PASSWORD_DEFAULT = "";
  public static final String SSL_TRUSTSTORE_TYPE_CONFIG = "ssl.truststore.type";
  protected static final String SSL_TRUSTSTORE_TYPE_DOC =
      "The type of trust store file.";
  protected static final String SSL_TRUSTSTORE_TYPE_DEFAULT = "JKS";
  public static final String SSL_TRUSTMANAGER_ALGORITHM_CONFIG = "ssl.trustmanager.algorithm";
  protected static final String SSL_TRUSTMANAGER_ALGORITHM_DOC =
      "The algorithm used by the trust manager factory for SSL connections. "
      + "Leave blank to use Jetty's default.";
  protected static final String SSL_TRUSTMANAGER_ALGORITHM_DEFAULT = "";
  public static final String SSL_PROTOCOL_CONFIG = "ssl.protocol";
  protected static final String SSL_PROTOCOL_DOC =
      "The SSL protocol used to generate the SslContextFactory.";
  protected static final String SSL_PROTOCOL_DEFAULT = "TLS";
  public static final String SSL_PROVIDER_CONFIG = "ssl.provider";
  protected static final String SSL_PROVIDER_DOC =
      "The SSL security provider name. Leave blank to use Jetty's default.";
  protected static final String SSL_PROVIDER_DEFAULT = "";
  public static final String SSL_CLIENT_AUTHENTICATION_CONFIG = "ssl.client.authentication";
  public static final String SSL_CLIENT_AUTHENTICATION_NONE = "NONE";
  public static final String SSL_CLIENT_AUTHENTICATION_REQUESTED = "REQUESTED";
  public static final String SSL_CLIENT_AUTHENTICATION_REQUIRED = "REQUIRED";
  protected static final String SSL_CLIENT_AUTHENTICATION_DOC =
      "SSL mutual auth. Set to NONE to disable SSL client authentication, set to REQUESTED to "
          + "request but not require SSL client authentication, and set to REQUIRED to require SSL "
          + "client authentication.";
  public static final ConfigDef.ValidString SSL_CLIENT_AUTHENTICATION_VALIDATOR =
      ConfigDef.ValidString.in(
          SSL_CLIENT_AUTHENTICATION_NONE,
          SSL_CLIENT_AUTHENTICATION_REQUESTED,
          SSL_CLIENT_AUTHENTICATION_REQUIRED
      );
  @Deprecated
  public static final String SSL_CLIENT_AUTH_CONFIG = "ssl.client.auth";
  protected static final String SSL_CLIENT_AUTH_DOC =
      "Whether or not to require the https client to authenticate via the server's trust store. "
          + "Deprecated; please use " + SSL_CLIENT_AUTHENTICATION_CONFIG + " instead.";
  protected static final boolean SSL_CLIENT_AUTH_DEFAULT = false;
  public static final String SSL_ENABLED_PROTOCOLS_CONFIG = "ssl.enabled.protocols";
  protected static final String SSL_ENABLED_PROTOCOLS_DOC =
      "The list of protocols enabled for SSL connections. Comma-separated list. "
      + "Leave blank to use Jetty's defaults.";
  protected static final String SSL_ENABLED_PROTOCOLS_DEFAULT = "";
  public static final String SSL_CIPHER_SUITES_CONFIG = "ssl.cipher.suites";
  protected static final String SSL_CIPHER_SUITES_DOC =
      "A list of SSL cipher suites. Leave blank to use Jetty's defaults.";
  protected static final String SSL_CIPHER_SUITES_DEFAULT = "";
  public static final String SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG =
      "ssl.endpoint.identification.algorithm";
  protected static final String SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_DOC =
      "The endpoint identification algorithm to validate the server hostname using the "
      + "server certificate.";
  protected static final String SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_DEFAULT = null;

  public static final String AUTHENTICATION_METHOD_CONFIG = "authentication.method";
  public static final String AUTHENTICATION_METHOD_NONE = "NONE";
  public static final String AUTHENTICATION_METHOD_BASIC = "BASIC";
  public static final String AUTHENTICATION_METHOD_BEARER = "BEARER";
  public static final String AUTHENTICATION_METHOD_DOC =
      "Method of authentication. Must be BASIC or BEARER to enable authentication. "
      + "For BASIC, you must supply a valid JAAS config file for the "
      + "'java.security.auth.login.config' system property for the appropriate authentication "
      + "provider. For BEARER, you must implement your own Application.createAuthenticator() "
      + "& Application.createLoginService() methods.";
  public static final ConfigDef.ValidString AUTHENTICATION_METHOD_VALIDATOR =
      ConfigDef.ValidString.in(
          AUTHENTICATION_METHOD_NONE,
          AUTHENTICATION_METHOD_BASIC,
          AUTHENTICATION_METHOD_BEARER
      );
  public static final String AUTHENTICATION_REALM_CONFIG = "authentication.realm";
  public static final String AUTHENTICATION_REALM_DOC =
      "Security realm to be used in authentication.";
  public static final String AUTHENTICATION_ROLES_CONFIG = "authentication.roles";
  public static final String AUTHENTICATION_ROLES_DOC = "Valid roles to authenticate against.";
  public static final List<String> AUTHENTICATION_ROLES_DEFAULT =
      unmodifiableList(Arrays.asList("*"));

  public static final String AUTHENTICATION_SKIP_PATHS = "authentication.skip.paths";
  public static final String AUTHENTICATION_SKIP_PATHS_DOC = "Comma separated list of paths that "
                                                             + "can be "
                                                             + "accessed without authentication";
  public static final String AUTHENTICATION_SKIP_PATHS_DEFAULT = "";

  public static final String WEBSOCKET_PATH_PREFIX_CONFIG = "websocket.path.prefix";
  public static final String WEBSOCKET_PATH_PREFIX_DOC =
      "Path under which this app can register websocket endpoints.";

  public static final String ENABLE_GZIP_COMPRESSION_CONFIG = "compression.enable";
  protected static final String ENABLE_GZIP_COMPRESSION_DOC = "Enable gzip compression";
  private static final boolean ENABLE_GZIP_COMPRESSION_DEFAULT = true;

  public static final String RESOURCE_EXTENSION_CLASSES_CONFIG = "resource.extension.classes";
  private static final String RESOURCE_EXTENSION_CLASSES_DOC = ""
      + "Zero or more classes that implement '" + ResourceExtension.class.getName()
      + "'. Each extension type will be called to add extensions to the rest server on start up.";

  public static final String REST_SERVLET_INITIALIZERS_CLASSES_CONFIG =
      "rest.servlet.initializor.classes";
  public static final String REST_SERVLET_INITIALIZERS_CLASSES_DOC =
      "Defines one or more initializer for the rest endpoint's ServletContextHandler. "
          + "Each initializer must implement Consumer<ServletContextHandler>. "
          + "It will be called to perform initialization of the handler, in order. "
          + "This is an internal feature and subject to change, "
          + "including changes to the Jetty version";

  public static final String WEBSOCKET_SERVLET_INITIALIZERS_CLASSES_CONFIG =
      "websocket.servlet.initializor.classes";
  public static final String WEBSOCKET_SERVLET_INITIALIZERS_CLASSES_DOC =
      "Defines one or more initializer for the websocket endpoint's ServletContextHandler. "
          + "Each initializer must implement Consumer<ServletContextHandler>. "
          + "It will be called to perform custom initialization of the handler, in order. "
          + "This is an internal feature and subject to change, "
          + "including changes to the Jetty version";

  public static final String IDLE_TIMEOUT_MS_CONFIG = "idle.timeout.ms";
  public static final String IDLE_TIMEOUT_MS_DOC =
          "The number of milliseconds to hold an idle session open for.";
  public static final long IDLE_TIMEOUT_MS_DEFAULT = 30_000;

  public static final String REQUEST_TIMEOUT_MS_CONFIG = "request.timeout.ms";
  public static final String REQUEST_TIMEOUT_MS_DOC =
          "Maximum time in milliseconds a single HTTP request is allowed to take before the "
          + "server aborts it and returns HTTP 504 Gateway Timeout. Guards against requests that "
          + "hold a worker thread indefinitely. A value of 0 (the default) or less disables "
          + "the timeout.";
  public static final long REQUEST_TIMEOUT_MS_DEFAULT = 0;

  public static final String REQUEST_TIMEOUT_INTERRUPT_ENABLE_CONFIG =
          "request.timeout.interrupt.enable";
  public static final String REQUEST_TIMEOUT_INTERRUPT_ENABLE_DOC =
          "When a request exceeds " + REQUEST_TIMEOUT_MS_CONFIG + ", also interrupt the worker "
          + "thread handling it. This can reclaim a thread blocked on an interruptible operation "
          + "(e.g. network I/O), but has no effect on CPU-bound work that does not check the "
          + "interrupt status, nor on non-interruptible blocking calls. Only has an effect when "
          + REQUEST_TIMEOUT_MS_CONFIG + " is greater than 0.";
  public static final boolean REQUEST_TIMEOUT_INTERRUPT_ENABLE_DEFAULT = false;

  public static final String THREAD_POOL_MIN_CONFIG = "thread.pool.min";
  public static final String THREAD_POOL_MIN_DOC =
          "The minimum number of threads will be started for HTTP Servlet server.";
  public static final int THREAD_POOL_MIN_DEFAULT = 8;

  public static final String THREAD_POOL_MAX_CONFIG = "thread.pool.max";
  public static final String THREAD_POOL_MAX_DOC =
          "The maximum number of threads will be started for HTTP Servlet server.";
  public static final int THREAD_POOL_MAX_DEFAULT = 200;

  public static final String REQUEST_QUEUE_CAPACITY_CONFIG = "request.queue.capacity";
  public static final String REQUEST_QUEUE_CAPACITY_DOC =
          "The capacity of request queue for each thread pool.";
  public static final int REQUEST_QUEUE_CAPACITY_DEFAULT = Integer.MAX_VALUE;

  public static final String JETTY_LEGACY_URI_COMPLIANCE = "jetty.legacy.uri.compliance";
  public static final String JETTY_LEGACY_URI_COMPLIANCE_DOC =
          "Enable legacy URI Compliance in Jetty.";
  public static final boolean JETTY_LEGACY_URI_COMPLIANCE_DEFAULT = false;

  public static final String REQUEST_QUEUE_CAPACITY_INITIAL_CONFIG = "request.queue.capacity.init";
  public static final String REQUEST_QUEUE_CAPACITY_INITIAL_DOC =
          "The initial capacity of request queue for each thread pool.";
  public static final int REQUEST_QUEUE_CAPACITY_INITIAL_DEFAULT = 128;

  public static final String REQUEST_QUEUE_CAPACITY_GROWBY_CONFIG = "request.queue.capacity.growby";
  public static final String REQUEST_QUEUE_CAPACITY_GROWBY_DOC =
          "The size of request queue will be increased by.";
  public static final int REQUEST_QUEUE_CAPACITY_GROWBY_DEFAULT = 64;

  /**
   * @link "https://www.eclipse.org/jetty/documentation/current/header-filter.html"
   * @link "https://www.eclipse.org/jetty/javadoc/9.4.28.v20200408/org/eclipse/jetty/servlets/HeaderFilter.html"
   **/
  public static final String RESPONSE_HTTP_HEADERS_CONFIG = "response.http.headers.config";
  public static final String RESPONSE_HTTP_HEADERS_DOC =
          "Set values for Jetty HTTP response headers";
  public static final String RESPONSE_HTTP_HEADERS_DEFAULT = "";

  public static final String CSRF_PREVENTION_ENABLED = "csrf.prevention.enable";
  public static final boolean CSRF_PREVENTION_ENABLED_DEFAULT = false;
  protected static final String CSRF_PREVENTION_ENABLED_DOC = "Enable token based CSRF prevention";

  public static final String CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT =
      "csrf.prevention.token.endpoint";
  public static final String CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT_DEFAULT = "/csrf";
  protected static final String CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT_DOC =
      "Endpoint to fetch the CSRF token. Token will be set in the Response header";

  public static final String CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES =
      "csrf.prevention.token.expiration.minutes";
  public static final int CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES_DEFAULT = 30;
  protected static final String CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES_DOC =
      "CSRF Token expiration period in minutes";

  public static final String CSRF_PREVENTION_TOKEN_MAX_ENTRIES =
      "csrf.prevention.token.max.entries";
  public static final int CSRF_PREVENTION_TOKEN_MAX_ENTRIES_DEFAULT = 10000;
  protected static final String CSRF_PREVENTION_TOKEN_MAX_ENTRIES_DOC =
      "Specifies the maximum number of entries the token cache may contain";

  private static final String DOS_FILTER_ENABLED_CONFIG = "dos.filter.enabled";
  private static final String DOS_FILTER_ENABLED_DOC =
      "Whether to enable DosFilter for the application. Default is false.";
  private static final boolean DOS_FILTER_ENABLED_DEFAULT = false;

  private static final String DOS_FILTER_MAX_REQUESTS_PER_SEC_CONFIG =
      "dos.filter.max.requests.per.sec";
  private static final String DOS_FILTER_MAX_REQUESTS_PER_SEC_DOC =
      "Maximum number of requests per second for the REST instance. Requests in excess of this "
          + "are first delayed, then throttled. Default is 25.";
  private static final int DOS_FILTER_MAX_REQUESTS_PER_SEC_DEFAULT = 25;

  private static final String DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_CONFIG =
      "dos.filter.max.requests.per.connection.per.sec";
  private static final String DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_DOC =
      "Maximum number of requests per second per ipaddress for the rest instance. "
          + "Requests in excess of this are first delayed, then throttled.";
  private static final int DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_DEFAULT = 25;

  private static final String DOS_FILTER_DELAY_MS_CONFIG = "dos.filter.delay.ms";
  private static final String DOS_FILTER_DELAY_MS_DOC =
      "Delay imposed on all requests over the rate limit, before they are considered at all: 100 "
          + "(ms) = Default, -1 = Reject request, 0 = No delay, any other value = Delay in ms";
  private static final Duration DOS_FILTER_DELAY_MS_DEFAULT = Duration.ofMillis(100);

  private static final String DOS_FILTER_MAX_WAIT_MS_CONFIG = "dos.filter.max.wait.ms";
  private static final String DOS_FILTER_MAX_WAIT_MS_DOC =
      "Length of time, in ms, to blocking wait for the throttle semaphore. Default is 50 ms.";
  private static final Duration DOS_FILTER_MAX_WAIT_MS_DEFAULT = Duration.ofMillis(50);

  private static final String DOS_FILTER_THROTTLED_REQUESTS_CONFIG =
      "dos.filter.throttled.requests";
  private static final String DOS_FILTER_THROTTLED_REQUESTS_DOC =
      "Number of requests over the rate limit able to be considered at once. Default is 5.";
  private static final int DOS_FILTER_THROTTLED_REQUESTS_DEFAULT = 5;

  private static final String DOS_FILTER_THROTTLE_MS_CONFIG = "dos.filter.throttle.ms";
  private static final String DOS_FILTER_THROTTLE_MS_DOC =
      "Length of time, in ms, to async wait for semaphore. Default is 30000L.";
  private static final Duration DOS_FILTER_THROTTLE_MS_DEFAULT = Duration.ofSeconds(30);

  private static final String DOS_FILTER_MAX_REQUEST_MS_CONFIG = "dos.filter.max.requests.ms";
  private static final String DOS_FILTER_MAX_REQUEST_MS_DOC =
      "Length of time, in ms, to allow the request to run. Default is 30000L.";
  private static final Duration DOS_FILTER_MAX_REQUEST_MS_DEFAULT = Duration.ofSeconds(30);

  private static final String DOS_FILTER_MAX_IDLE_TRACKER_MS_CONFIG =
      "dos.filter.max.idle.tracker.ms";
  private static final String DOS_FILTER_MAX_IDLE_TRACKER_MS_DOC =
      "Length of time, in ms, to keep track of request rates for a connection, before deciding "
          + "that the user has gone away, and discarding it. Default is 30000L.";
  private static final Duration DOS_FILTER_MAX_IDLE_TRACKER_MS_DEFAULT = Duration.ofSeconds(30);

  private static final String DOS_FILTER_INSERT_HEADERS_CONFIG = "dos.filter.insert.headers";
  private static final String DOS_FILTER_INSERT_HEADERS_DOC =
      "If true, insert the DoSFilter headers into the response. Defaults to true.";
  private static final boolean DOS_FILTER_INSERT_HEADERS_DEFAULT = true;

  private static final String DOS_FILTER_IP_WHITELIST_CONFIG = "dos.filter.ip.whitelist";
  private static final String DOS_FILTER_IP_WHITELIST_DOC =
      "A comma-separated list of IP addresses that will not be rate limited.";
  private static final List<String> DOS_FILTER_IP_WHITELIST_DEFAULT = emptyList();

  private static final String DOS_FILTER_MANAGED_ATTR_CONFIG = "dos.filter.managed.attr";
  private static final String DOS_FILTER_MANAGED_ATTR_DOC =
      "If set to true, then this servlet is set as a ServletContext attribute with the filter "
          + "name as the attribute name. This allows a context external mechanism (for example, "
          + "JMX via ContextHandler.MANAGED_ATTRIBUTES) to manage the configuration of the filter."
          + "Default is false.";
  private static final boolean DOS_FILTER_MANAGED_ATTR_DEFAULT = false;

  private static final String DOS_FILTER_TENANT_ENABLED_CONFIG = "dos.filter.tenant.enabled";
  private static final String DOS_FILTER_TENANT_ENABLED_DOC =
      "Whether to enable per-tenant DoS filtering. This prevents noisy tenants from exhausting "
          + "the global DoS filter. Default is false.";
  private static final boolean DOS_FILTER_TENANT_ENABLED_DEFAULT = false;

  private static final String DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_CONFIG =
      "dos.filter.tenant.max.requests.per.sec";
  private static final String DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_DOC =
      "Maximum number of requests per second per tenant. Requests in excess of this "
          + "are first delayed, then throttled. Default is 25";
  private static final int DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_DEFAULT = 25;

  private static final String DOS_FILTER_TENANT_DRY_RUN_ENABLED_CONFIG =
      "dos.filter.tenant.dry.run.enabled";
  private static final String DOS_FILTER_TENANT_DRY_RUN_ENABLED_DOC =
      "This is temporary config for tenant rate limit testing. "
          + "When true, enables tenant extraction and classification logging without actually "
          + "performing tenant-based rate limiting. Default is false.";
  private static final boolean DOS_FILTER_TENANT_DRY_RUN_ENABLED_DEFAULT = false;

  private static final String SERVER_CONNECTION_LIMIT = "server.connection.limit";
  private static final String SERVER_CONNECTION_LIMIT_DOC =
      "Limits the number of active connections on that server to the configured number. Once that "
          + "limit is reached further connections will not be accepted until the number of active "
          + "connections goes below that limit again. Active connections here means all already "
          + "opened connections plus all connections that are in the process of being accepted. "
          + "If the limit is set to a non-positive number, no limit is applied. Default is 0.";
  private static final int SERVER_CONNECTION_LIMIT_DEFAULT = 0;

  // For rest-utils applications connectors correspond to configured listeners. See
  // ApplicationServer#parseListeners for more details.
  private static final String CONNECTOR_CONNECTION_LIMIT = "connector.connection.limit";
  private static final String CONNECTOR_CONNECTION_LIMIT_DOC =
      "Limits the number of active connections per connector to the configured number. Once that "
          + "limit is reached further connections will not be accepted until the number of active "
          + "connections goes below that limit again. Active connections here means all already "
          + "opened connections plus all connections that are in the process of being accepted. "
          + "If the limit is set to a non-positive number, no limit is applied. Default is 0.";
  private static final int CONNECTOR_CONNECTION_LIMIT_DEFAULT = 0;

  public static final String HTTP2_ENABLED_CONFIG = "http2.enabled";
  protected static final String HTTP2_ENABLED_DOC =
      "If true, enable HTTP/2 connections. Connections will default to HTTP/2 not HTTP/1.1 "
          + "for clients that support it. Only takes effect if the server is running on a "
          + "Java 11 JVM or later. Default is true.";
  protected static final boolean HTTP2_ENABLED_DEFAULT = true;

  public static final String SNI_CHECK_ENABLED_CONFIG = "sni.check.enabled";
  protected static final String SNI_CHECK_ENABLED_DOC =
      "Whether or not to check the SNI against the Host header. If the values don't match, "
          + "returns a 421 misdirected response. Default is false.";
  protected static final boolean SNI_CHECK_ENABLED_DEFAULT = false;

  public static final String PREFIX_SNI_CHECK_ENABLED_CONFIG =
      "prefix.sni.check.enabled";
  protected static final String PREFIX_SNI_CHECK_ENABLED_DOC =
      "Whether or not to check if the Host header starts with the same prefix from SNI. "
          + "If the Host header does not start with the prefix from SNI, returns a 421 "
          + "misdirected response. Default is false.";
  protected static final boolean PREFIX_SNI_CHECK_ENABLED_DEFAULT = false;

  public static final String PREFIX_SNI_PREFIX_CONFIG = "prefix.sni.prefix";
  protected static final String PREFIX_SNI_PREFIX_DOC =
      "The prefix to check against the Host header when prefix SNI checking is enabled. "
          + "Default is empty string.";
  protected static final String PREFIX_SNI_PREFIX_DEFAULT = "";

  public static final String SNI_HOST_CHECK_ENABLED_CONFIG = "sni.host.check.enabled";
  protected static final String SNI_HOST_CHECK_ENABLED_DOC =
      "Whether or not to enable SNI host checking in SecureRequestCustomizer. If disabled, "
          + "SNI host checking will be disabled for all HTTPS connections. Default is true.";
  protected static final boolean SNI_HOST_CHECK_ENABLED_DEFAULT = true;

  public static final String EXPECTED_SNI_HEADERS_CONFIG = "expected.sni.headers";
  protected static final String EXPECTED_SNI_HEADERS_DOC =
      "Comma-separated list of expected SNI headers for incoming connections. If a value is "
          + "present, log a warning when handling connections, but do not reject the connection.";
  protected static final String EXPECTED_SNI_HEADERS_DEFAULT = "";

  public static final String REJECT_INVALID_SNI_HEADERS_CONFIG = "reject.invalid.sni.headers";
  protected static final String REJECT_INVALID_SNI_HEADERS_DOC =
      "If true, reject incoming requests whose SNI header does not match the configured list "
          + "of expected SNI headers (see " + EXPECTED_SNI_HEADERS_CONFIG + ") with an HTTP 400 "
          + "response. If false (default), a warning is logged but the request is allowed.";
  protected static final boolean REJECT_INVALID_SNI_HEADERS_DEFAULT = false;

  public static final String PROXY_PROTOCOL_ENABLED_CONFIG =
      "proxy.protocol.enabled";
  protected static final String PROXY_PROTOCOL_ENABLED_DOC =
      "If true, enable support for the PROXY protocol. When enabled, the server will "
          + "automatically detect whether PROXY protocol headers are present, and if they are, "
          + "whether V1 or V2 of the protocol is in use. When the headers are present, the actual "
          + "IP address and port of the client will be visible when the request is handled. If "
          + "the headers are not present, requests will be processed normally, but if the server "
          + "runs behind a load balancer, the request will appear to come from the the IP address "
          + "and port of the load balancer. See "
          + "https://www.haproxy.org/download/1.8/doc/proxy-protocol.txt for more information. "
          + "Default is false.";
  protected static final boolean PROXY_PROTOCOL_ENABLED_DEFAULT = false;

  public static final String PROXY_PROTOCOL_ACCEPTED_IP_RANGE_CONFIG =
      "proxy.protocol.accepted.ip.range";
  protected static final String PROXY_PROTOCOL_ACCEPTED_IP_RANGE_DOC =
      "If set, the server will only use PROXY protocol header information from connections "
          + "whose peer IP address falls within the specified CIDR range (e.g., '10.240.0.0/16'). "
          + "Connections from outside this range will have their PROXY protocol data ignored, "
          + "and the raw peer IP will be used instead. This prevents IP spoofing during migrations "
          + "where some connections come through a proxy (e.g., Envoy) and others do not. "
          + "If empty (default), PROXY protocol data is used unconditionally when "
          + "proxy.protocol.enabled is true.";
  protected static final String PROXY_PROTOCOL_ACCEPTED_IP_RANGE_DEFAULT = "";

  public static final String PROXY_PROTOCOL_MAX_HEADER_BYTES_CONFIG =
      "proxy.protocol.max.header.bytes";
  protected static final String PROXY_PROTOCOL_MAX_HEADER_BYTES_DOC =
      "Maximum size in bytes of a PROXY protocol V2 header (address block plus TLVs) that the "
          + "server accepts. Connections sending a larger header are rejected. Jetty's built-in "
          + "default is 1024 bytes, which is too small when the proxy attaches large TLVs such as "
          + "authentication tokens. The PROXY protocol V2 limit is 65535. Default is 8192.";
  protected static final int PROXY_PROTOCOL_MAX_HEADER_BYTES_DEFAULT = 8 * 1024;
  protected static final ConfigDef.Range PROXY_PROTOCOL_MAX_HEADER_BYTES_VALIDATOR =
      ConfigDef.Range.between(1, 65535);

  public static final String SUPPRESS_STACK_TRACE_IN_RESPONSE = "suppress.stack.trace.response";

  protected static final String SUPPRESS_STACK_TRACE_IN_RESPONSE_DOC =
      "If true, enable overall error handling for any uncaught errors in handlers pipeline. "
          + "This ensures that no stack traces are included in responses to clients.";

  protected static final String MAX_RESPONSE_HEADER_SIZE_CONFIG =
      "max.response.header.size";
  protected static final String MAX_RESPONSE_HEADER_SIZE_DOC =
      "Maximum buffer size for jetty response headers in bytes";
  protected static final int MAX_RESPONSE_HEADER_SIZE_DEFAULT = 8192;

  protected static final String MAX_REQUEST_HEADER_SIZE_CONFIG =
      "max.request.header.size";
  protected static final String MAX_REQUEST_HEADER_SIZE_DOC =
      "Maximum buffer size for jetty request headers in bytes";
  protected static final int MAX_REQUEST_HEADER_SIZE_DEFAULT = 8192;

  protected static final String NETWORK_FORWARDED_REQUEST_ENABLE_CONFIG =
          "network.forwarded.request.customizer.enable";
  protected static final String NETWORK_FORWARDED_REQUEST_ENABLE_DOC =
          "If true, forwarded requests will propagate the original IP address "
              + "to remoteAddr based on what is provided through HTTP headers.";
  protected static final boolean NETWORK_FORWARDED_REQUEST_ENABLE_DEAFULT = false;

  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_CONFIG =
      "network.traffic.rate.limit.enable";
  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_DOC =
      "Whether to enable network traffic rate-limiting. Default is false";
  protected static final boolean NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_DEFAULT = false;

  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_CONFIG =
      "network.traffic.rate.limit.backend";
  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_DOC =
      "The rate-limiting backend to use. The options are 'guava', and 'resilience4j'."
          + "Default is 'guava'.";
  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_DEFAULT = "guava";

  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_CONFIG =
      "network.traffic.rate.limit.bytes.per.sec";
  protected static final String NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_DOC =
      "The maximum number of bytes to emit per second for the network traffic. Default is 20MiB.";
  protected static final Integer NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_DEFAULT =
      20 * 1024 * 1024;
  protected static final ConfigDef.Range NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_VALIDATOR =
      ConfigDef.Range.atLeast(1);

  protected static final boolean SUPPRESS_STACK_TRACE_IN_RESPONSE_DEFAULT = true;

  public static final String RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_CONFIG =
          "return.429.instead.of.500.for.jetty.response.errors";
  protected static final String RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_DOC =
          "If true, return 429 Too Many Requests instead of 500 Internal Server Error "
                  + "for errors coming from Jetty response handlers, the particular error being "
                  + "'Response does not exist (likely recycled)'. "
                  + "Default is false.";
  protected static final boolean RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_DEFAULT =
          false;

  public static final String DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_CONFIG =
          "disable.response.size.metrics.collection";
  protected static final String DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_DOC =
          "If true, we not will use the counting output stream to collect "
                  + "response size metrics. Default is false.";
  protected static final boolean DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_DEFAULT =
          false;

  static final List<String> SUPPORTED_URI_SCHEMES =
      unmodifiableList(Arrays.asList("http", "https"));

  protected final boolean doLog;

  public static ConfigDef baseConfigDef() {
    return baseConfigDef(
        PORT_CONFIG_DEFAULT,
        LISTENERS_DEFAULT
    );
  }

  public static ConfigDef baseConfigDef(
      int port,
      String listeners
  ) {
    return baseConfigDef(
        port,
        listeners,
        RESPONSE_MEDIATYPE_PREFERRED_CONFIG_DEFAULT,
        RESPONSE_MEDIATYPE_DEFAULT_CONFIG_DEFAULT,
        METRICS_JMX_PREFIX_DEFAULT
    );
  }

  public static ConfigDef baseConfigDef(
      int port,
      String listeners,
      String responseMediatypePreferred,
      String responseMediatypeDefault
  ) {
    return baseConfigDef(
        port,
        listeners,
        responseMediatypePreferred,
        responseMediatypeDefault,
        METRICS_JMX_PREFIX_DEFAULT
    );
  }

  public static ConfigDef baseConfigDef(
      int port,
      String listeners,
      String responseMediatypePreferred,
      String responseMediatypeDefault,
      String metricsJmxPrefix
  ) {
    return incompleteBaseConfigDef()
        .define(
            PORT_CONFIG,
            Type.INT,
            port,
            Importance.LOW,
            PORT_CONFIG_DOC
        ).define(
            LISTENERS_CONFIG,
            Type.LIST,
            listeners,
            Importance.HIGH,
            LISTENERS_DOC
        ).define(
            RESPONSE_MEDIATYPE_PREFERRED_CONFIG,
            Type.LIST,
            responseMediatypePreferred,
            Importance.LOW,
            RESPONSE_MEDIATYPE_PREFERRED_CONFIG_DOC
        ).define(
            RESPONSE_MEDIATYPE_DEFAULT_CONFIG,
            Type.STRING,
            responseMediatypeDefault,
            Importance.LOW,
            RESPONSE_MEDIATYPE_DEFAULT_CONFIG_DOC
        ).define(
            METRICS_JMX_PREFIX_CONFIG,
            Type.STRING,
            metricsJmxPrefix,
            Importance.LOW,
            METRICS_JMX_PREFIX_DOC
        );
  }

  // CHECKSTYLE_RULES.OFF: MethodLength
  private static ConfigDef incompleteBaseConfigDef() {
    // CHECKSTYLE_RULES.ON: MethodLength
    return new ConfigDef()
        .define(
            DEBUG_CONFIG,
            Type.BOOLEAN,
            DEBUG_CONFIG_DEFAULT,
            Importance.LOW,
            DEBUG_CONFIG_DOC
        ).define(
            SHUTDOWN_GRACEFUL_MS_CONFIG,
            Type.INT,
            SHUTDOWN_GRACEFUL_MS_DEFAULT,
            Importance.LOW,
            SHUTDOWN_GRACEFUL_MS_DOC
        ).define(
            ACCESS_CONTROL_ALLOW_ORIGIN_CONFIG,
            Type.STRING,
            ACCESS_CONTROL_ALLOW_ORIGIN_DEFAULT,
            Importance.LOW,
            ACCESS_CONTROL_ALLOW_ORIGIN_DOC
        ).define(
            ACCESS_CONTROL_ALLOW_METHODS,
            Type.STRING,
            ACCESS_CONTROL_ALLOW_METHODS_DEFAULT,
            Importance.LOW,
            ACCESS_CONTROL_ALLOW_METHODS_DOC
        ).define(
            ACCESS_CONTROL_ALLOW_HEADERS,
            Type.STRING,
            ACCESS_CONTROL_ALLOW_HEADERS_DEFAULT,
            Importance.LOW,
            ACCESS_CONTROL_ALLOW_HEADERS_DOC
        ).define(
            ACCESS_CONTROL_EXPOSE_HEADERS,
            Type.STRING,
            ACCESS_CONTROL_EXPOSE_HEADERS_DEFAULT,
            Importance.LOW,
            ACCESS_CONTROL_EXPOSE_HEADERS_DOC
        ).define(
            ACCESS_CONTROL_SKIP_OPTIONS,
            Type.BOOLEAN,
            ACCESS_CONTROL_SKIP_OPTIONS_DEFAULT,
            Importance.LOW,
            ACCESS_CONTROL_SKIP_OPTIONS_DOC
        ).define(
            REJECT_OPTIONS_REQUEST,
            Type.BOOLEAN,
            REJECT_OPTIONS_REQUEST_DEFAULT,
            Importance.LOW,
            REJECT_OPTIONS_REQUEST_DOC
        )
        .define(
            REQUEST_LOGGER_NAME_CONFIG,
            Type.STRING,
            REQUEST_LOGGER_NAME_DEFAULT,
            Importance.LOW,
            REQUEST_LOGGER_NAME_DOC
        ).define(
            METRICS_REPORTER_CLASSES_CONFIG,
            Type.LIST,
            METRICS_REPORTER_CLASSES_DEFAULT,
            Importance.LOW,
            METRICS_REPORTER_CLASSES_DOC
        ).define(
            METRICS_SAMPLE_WINDOW_MS_CONFIG,
            Type.LONG,
            METRICS_SAMPLE_WINDOW_MS_DEFAULT,
            ConfigDef.Range.atLeast(0),
            Importance.LOW,
            METRICS_SAMPLE_WINDOW_MS_DOC
        ).define(
            METRICS_NUM_SAMPLES_CONFIG,
            Type.INT,
            METRICS_NUM_SAMPLES_DEFAULT,
            ConfigDef.Range.atLeast(1),
            Importance.LOW,
            METRICS_NUM_SAMPLES_DOC
        ).define(
            METRICS_TAGS_CONFIG,
            Type.LIST,
            METRICS_TAGS_DEFAULT,
            Importance.LOW,
            METRICS_TAGS_DOC
        ).define(
            METRICS_LATENCY_SLO_SLA_ENABLE_CONFIG,
            Type.BOOLEAN,
            METRICS_LATENCY_SLO_SLA_ENABLE_DEFAULT,
            Importance.LOW,
            METRICS_LATENCY_SLO_SLA_ENABLE_DOC
        ).define(
            METRICS_LATENCY_SLO_MS_CONFIG,
            Type.LONG,
            METRICS_LATENCY_SLO_MS_DEFAULT,
            Importance.LOW,
            METRICS_LATENCY_SLO_MS_DOC
        ).define(
            METRICS_LATENCY_SLA_MS_CONFIG,
            Type.LONG,
            METRICS_LATENCY_SLA_MS_DEFAULT,
            Importance.LOW,
            METRICS_LATENCY_SLA_MS_DOC
        ).define(
            PERCENTILE_MAX_LATENCY_MS_CONFIG,
            Type.DOUBLE,
            PERCENTILE_MAX_LATENCY_MS_DEFAULT,
            ConfigDef.Range.atLeast(0),
            Importance.LOW,
            PERCENTILE_MAX_LATENCY_MS_DOC
        ).define(
            METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_CONFIG,
            Type.BOOLEAN,
            METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_DEFAULT,
            Importance.LOW,
            METRICS_GLOBAL_STATS_REQUEST_TAGS_ENABLE_DOC
        ).define(
            SSL_SPIRE_ENABLED_CONFIG,
            Type.BOOLEAN,
            SSL_SPIRE_ENABLED_DEFAULT,
            Importance.LOW,
            SSL_SPIRE_ENABLED_DOC
        ).define(
            SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG,
            Type.BOOLEAN,
            SSL_SPIRE_TRUST_ONLY_ENABLED_DEFAULT,
            Importance.LOW,
            SSL_SPIRE_TRUST_ONLY_ENABLED_DOC
        ).define(
            SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_CONFIG,
            Type.LIST,
            SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_DEFAULT,
            Importance.LOW,
            SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_DOC
        ).define(
            SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_CONFIG,
            Type.BOOLEAN,
            SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_DEFAULT,
            Importance.LOW,
            SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_DOC
        ).define(
            SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG,
            Type.BOOLEAN,
            SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_DEFAULT,
            Importance.LOW,
            SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_DOC
        ).define(
            SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG,
            Type.LIST,
            SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_DEFAULT,
            Importance.LOW,
            SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_DOC
        ).define(
            SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_CONFIG,
            Type.LIST,
            SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_DEFAULT,
            Importance.LOW,
            SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_DOC
        ).define(
            SSL_SECURITY_REVOKED_CERTIFICATE_IDS_CONFIG,
            Type.STRING,
            SSL_SECURITY_REVOKED_CERTIFICATE_IDS_DEFAULT,
            Importance.LOW,
            SSL_SECURITY_REVOKED_CERTIFICATE_IDS_DOC
        ).define(
            SSL_KEYSTORE_RELOAD_CONFIG,
            Type.BOOLEAN,
            SSL_KEYSTORE_RELOAD_DEFAULT,
            Importance.LOW,
            SSL_KEYSTORE_RELOAD_DOC
        ).define(
            SSL_KEYSTORE_LOCATION_CONFIG,
            Type.STRING,
            SSL_KEYSTORE_LOCATION_DEFAULT,
            Importance.HIGH,
            SSL_KEYSTORE_LOCATION_DOC
        ).define(
            SSL_KEYSTORE_WATCH_LOCATION_CONFIG,
            Type.STRING,
            SSL_KEYSTORE_WATCH_LOCATION_DEFAULT,
            Importance.LOW,
            SSL_KEYSTORE_WATCH_LOCATION_DOC
        ).define(
            SSL_KEYSTORE_PASSWORD_CONFIG,
            Type.PASSWORD,
            SSL_KEYSTORE_PASSWORD_DEFAULT,
            Importance.HIGH,
            SSL_KEYSTORE_PASSWORD_DOC
        ).define(
            SSL_KEY_PASSWORD_CONFIG,
            Type.PASSWORD,
            SSL_KEY_PASSWORD_DEFAULT,
            Importance.HIGH,
            SSL_KEY_PASSWORD_DOC
        ).define(
            SSL_KEYSTORE_TYPE_CONFIG,
            Type.STRING,
            SSL_KEYSTORE_TYPE_DEFAULT,
            Importance.MEDIUM,
            SSL_KEYSTORE_TYPE_DOC
        ).define(
            SSL_KEYMANAGER_ALGORITHM_CONFIG,
            Type.STRING,
            SSL_KEYMANAGER_ALGORITHM_DEFAULT,
            Importance.LOW,
            SSL_KEYMANAGER_ALGORITHM_DOC
        ).define(
            SSL_TRUSTSTORE_LOCATION_CONFIG,
            Type.STRING,
            SSL_TRUSTSTORE_LOCATION_DEFAULT,
            Importance.HIGH,
            SSL_TRUSTSTORE_LOCATION_DOC
        ).define(
            SSL_TRUSTSTORE_PASSWORD_CONFIG,
            Type.PASSWORD,
            SSL_TRUSTSTORE_PASSWORD_DEFAULT,
            Importance.HIGH,
            SSL_TRUSTSTORE_PASSWORD_DOC)
        .define(
            SSL_TRUSTSTORE_TYPE_CONFIG,
            Type.STRING,
            SSL_TRUSTSTORE_TYPE_DEFAULT,
            Importance.MEDIUM,
            SSL_TRUSTSTORE_TYPE_DOC)
        .define(
            SSL_TRUSTMANAGER_ALGORITHM_CONFIG,
            Type.STRING,
            SSL_TRUSTMANAGER_ALGORITHM_DEFAULT,
            Importance.LOW,
            SSL_TRUSTMANAGER_ALGORITHM_DOC
        ).define(
            SSL_PROTOCOL_CONFIG,
            Type.STRING,
            SSL_PROTOCOL_DEFAULT,
            Importance.MEDIUM,
            SSL_PROTOCOL_DOC)
        .define(
            SSL_PROVIDER_CONFIG,
            Type.STRING,
            SSL_PROVIDER_DEFAULT,
            Importance.MEDIUM,
            SSL_PROVIDER_DOC
        ).define(
            SSL_CLIENT_AUTHENTICATION_CONFIG,
            Type.STRING,
            SSL_CLIENT_AUTHENTICATION_NONE,
            SSL_CLIENT_AUTHENTICATION_VALIDATOR,
            Importance.MEDIUM,
            SSL_CLIENT_AUTHENTICATION_DOC
        ).define(
            SSL_CLIENT_AUTH_CONFIG,
            Type.BOOLEAN,
            SSL_CLIENT_AUTH_DEFAULT,
            Importance.MEDIUM,
            SSL_CLIENT_AUTH_DOC
        ).define(
            SSL_ENABLED_PROTOCOLS_CONFIG,
            Type.LIST,
            SSL_ENABLED_PROTOCOLS_DEFAULT,
            Importance.MEDIUM,
            SSL_ENABLED_PROTOCOLS_DOC
        ).define(
            SSL_CIPHER_SUITES_CONFIG,
            Type.LIST,
            SSL_CIPHER_SUITES_DEFAULT,
            Importance.LOW,
            SSL_CIPHER_SUITES_DOC
        ).define(
            SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG,
            Type.STRING,
            SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_DEFAULT,
            Importance.LOW,
            SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_DOC
        ).define(
            AUTHENTICATION_METHOD_CONFIG,
            Type.STRING,
            AUTHENTICATION_METHOD_NONE,
            AUTHENTICATION_METHOD_VALIDATOR,
            Importance.LOW,
            AUTHENTICATION_METHOD_DOC
        ).define(
            AUTHENTICATION_REALM_CONFIG,
            Type.STRING,
            "",
            Importance.LOW,
            AUTHENTICATION_REALM_DOC
        ).define(
            AUTHENTICATION_ROLES_CONFIG,
            Type.LIST,
            AUTHENTICATION_ROLES_DEFAULT,
            Importance.LOW,
            AUTHENTICATION_ROLES_DOC
        ).define(
            AUTHENTICATION_SKIP_PATHS,
            Type.LIST,
            AUTHENTICATION_SKIP_PATHS_DEFAULT,
            Importance.LOW,
            AUTHENTICATION_SKIP_PATHS_DOC
        ).define(
            ENABLE_GZIP_COMPRESSION_CONFIG,
            Type.BOOLEAN,
            ENABLE_GZIP_COMPRESSION_DEFAULT,
            Importance.LOW,
            ENABLE_GZIP_COMPRESSION_DOC
        ).define(
            WEBSOCKET_PATH_PREFIX_CONFIG,
            Type.STRING,
            "/ws",
            Importance.LOW,
            WEBSOCKET_PATH_PREFIX_DOC
        ).define(
            RESOURCE_EXTENSION_CLASSES_CONFIG,
            Type.LIST,
            emptyList(),
            Importance.LOW,
            RESOURCE_EXTENSION_CLASSES_DOC
        ).define(
            REST_SERVLET_INITIALIZERS_CLASSES_CONFIG,
            Type.LIST,
            emptyList(),
            Importance.LOW,
            REST_SERVLET_INITIALIZERS_CLASSES_DOC
        ).define(
            WEBSOCKET_SERVLET_INITIALIZERS_CLASSES_CONFIG,
            Type.LIST,
            emptyList(),
            Importance.LOW,
            WEBSOCKET_SERVLET_INITIALIZERS_CLASSES_DOC
        ).define(
            IDLE_TIMEOUT_MS_CONFIG,
            Type.LONG,
            IDLE_TIMEOUT_MS_DEFAULT,
            Importance.LOW,
            IDLE_TIMEOUT_MS_DOC
        ).define(
            REQUEST_TIMEOUT_MS_CONFIG,
            Type.LONG,
            REQUEST_TIMEOUT_MS_DEFAULT,
            Importance.LOW,
            REQUEST_TIMEOUT_MS_DOC
        ).define(
            REQUEST_TIMEOUT_INTERRUPT_ENABLE_CONFIG,
            Type.BOOLEAN,
            REQUEST_TIMEOUT_INTERRUPT_ENABLE_DEFAULT,
            Importance.LOW,
            REQUEST_TIMEOUT_INTERRUPT_ENABLE_DOC
        ).define(
            THREAD_POOL_MIN_CONFIG,
            Type.INT,
            THREAD_POOL_MIN_DEFAULT,
            Importance.LOW,
            THREAD_POOL_MIN_DOC
        ).define(
            THREAD_POOL_MAX_CONFIG,
            Type.INT,
            THREAD_POOL_MAX_DEFAULT,
            Importance.LOW,
            THREAD_POOL_MAX_DOC
        ).define(
            REQUEST_QUEUE_CAPACITY_INITIAL_CONFIG,
            Type.INT,
            REQUEST_QUEUE_CAPACITY_INITIAL_DEFAULT,
            Importance.LOW,
            REQUEST_QUEUE_CAPACITY_INITIAL_DOC
        ).define(
            REQUEST_QUEUE_CAPACITY_CONFIG,
            Type.INT,
            REQUEST_QUEUE_CAPACITY_DEFAULT,
            Importance.LOW,
            REQUEST_QUEUE_CAPACITY_DOC
        ).define(
            JETTY_LEGACY_URI_COMPLIANCE,
            Type.BOOLEAN,
            JETTY_LEGACY_URI_COMPLIANCE_DEFAULT,
            Importance.LOW,
            JETTY_LEGACY_URI_COMPLIANCE_DOC
        ).define(
            REQUEST_QUEUE_CAPACITY_GROWBY_CONFIG,
            Type.INT,
            REQUEST_QUEUE_CAPACITY_GROWBY_DEFAULT,
            Importance.LOW,
            REQUEST_QUEUE_CAPACITY_GROWBY_DOC
        ).define(
            RESPONSE_HTTP_HEADERS_CONFIG,
            Type.STRING,
            RESPONSE_HTTP_HEADERS_DEFAULT,
            Importance.LOW,
            RESPONSE_HTTP_HEADERS_DOC
        ).define(
            CSRF_PREVENTION_ENABLED,
            Type.BOOLEAN,
            CSRF_PREVENTION_ENABLED_DEFAULT,
            Importance.LOW,
            CSRF_PREVENTION_ENABLED_DOC
        ).define(
            CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT,
            Type.STRING,
            CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT_DEFAULT,
            Importance.LOW,
            CSRF_PREVENTION_TOKEN_FETCH_ENDPOINT_DOC
        ).define(
            CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES,
            Type.INT,
            CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES_DEFAULT,
            Importance.LOW,
            CSRF_PREVENTION_TOKEN_EXPIRATION_MINUTES_DOC
        ).define(
            CSRF_PREVENTION_TOKEN_MAX_ENTRIES,
            Type.INT,
            CSRF_PREVENTION_TOKEN_MAX_ENTRIES_DEFAULT,
            Importance.LOW,
            CSRF_PREVENTION_TOKEN_MAX_ENTRIES_DOC
        ).define(
            DOS_FILTER_ENABLED_CONFIG,
            Type.BOOLEAN,
            DOS_FILTER_ENABLED_DEFAULT,
            Importance.LOW,
            DOS_FILTER_ENABLED_DOC
        ).define(
            DOS_FILTER_MAX_REQUESTS_PER_SEC_CONFIG,
            Type.INT,
            DOS_FILTER_MAX_REQUESTS_PER_SEC_DEFAULT,
            Importance.LOW,
            DOS_FILTER_MAX_REQUESTS_PER_SEC_DOC
        ).define(
            DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_CONFIG,
            Type.INT,
            DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_DEFAULT,
            Importance.LOW,
            DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_DOC
        ).define(
            DOS_FILTER_DELAY_MS_CONFIG,
            Type.LONG,
            DOS_FILTER_DELAY_MS_DEFAULT.toMillis(),
            Importance.LOW,
            DOS_FILTER_DELAY_MS_DOC
        ).define(
            DOS_FILTER_MAX_WAIT_MS_CONFIG,
            Type.LONG,
            DOS_FILTER_MAX_WAIT_MS_DEFAULT.toMillis(),
            Importance.LOW,
            DOS_FILTER_MAX_WAIT_MS_DOC
        ).define(
            DOS_FILTER_THROTTLED_REQUESTS_CONFIG,
            Type.INT,
            DOS_FILTER_THROTTLED_REQUESTS_DEFAULT,
            Importance.LOW,
            DOS_FILTER_THROTTLED_REQUESTS_DOC
        ).define(
            DOS_FILTER_THROTTLE_MS_CONFIG,
            Type.LONG,
            DOS_FILTER_THROTTLE_MS_DEFAULT.toMillis(),
            Importance.LOW,
            DOS_FILTER_THROTTLE_MS_DOC
        ).define(
            DOS_FILTER_MAX_REQUEST_MS_CONFIG,
            Type.LONG,
            DOS_FILTER_MAX_REQUEST_MS_DEFAULT.toMillis(),
            Importance.LOW,
            DOS_FILTER_MAX_REQUEST_MS_DOC
        ).define(
            DOS_FILTER_MAX_IDLE_TRACKER_MS_CONFIG,
            Type.LONG,
            DOS_FILTER_MAX_IDLE_TRACKER_MS_DEFAULT.toMillis(),
            Importance.LOW,
            DOS_FILTER_MAX_IDLE_TRACKER_MS_DOC
        ).define(
            DOS_FILTER_INSERT_HEADERS_CONFIG,
            Type.BOOLEAN,
            DOS_FILTER_INSERT_HEADERS_DEFAULT,
            Importance.LOW,
            DOS_FILTER_INSERT_HEADERS_DOC
        ).define(
            DOS_FILTER_IP_WHITELIST_CONFIG,
            Type.LIST,
            DOS_FILTER_IP_WHITELIST_DEFAULT,
            Importance.LOW,
            DOS_FILTER_IP_WHITELIST_DOC
        ).define(
            DOS_FILTER_MANAGED_ATTR_CONFIG,
            Type.BOOLEAN,
            DOS_FILTER_MANAGED_ATTR_DEFAULT,
            Importance.LOW,
            DOS_FILTER_MANAGED_ATTR_DOC
        ).define(
            DOS_FILTER_TENANT_ENABLED_CONFIG,
            Type.BOOLEAN,
            DOS_FILTER_TENANT_ENABLED_DEFAULT,
            Importance.LOW,
            DOS_FILTER_TENANT_ENABLED_DOC
        ).define(
            DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_CONFIG,
            Type.INT,
            DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_DEFAULT,
            Importance.LOW,
            DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_DOC
        ).define(
            DOS_FILTER_TENANT_DRY_RUN_ENABLED_CONFIG,
            Type.BOOLEAN,
            DOS_FILTER_TENANT_DRY_RUN_ENABLED_DEFAULT,
            Importance.LOW,
            DOS_FILTER_TENANT_DRY_RUN_ENABLED_DOC
        ).define(
            SERVER_CONNECTION_LIMIT,
            Type.INT,
            SERVER_CONNECTION_LIMIT_DEFAULT,
            Importance.LOW,
            SERVER_CONNECTION_LIMIT_DOC
        ).define(
            CONNECTOR_CONNECTION_LIMIT,
            Type.INT,
            CONNECTOR_CONNECTION_LIMIT_DEFAULT,
            Importance.LOW,
            CONNECTOR_CONNECTION_LIMIT_DOC
        ).define(
            HTTP2_ENABLED_CONFIG,
            Type.BOOLEAN,
            HTTP2_ENABLED_DEFAULT,
            Importance.LOW,
            HTTP2_ENABLED_DOC
        ).define(
            SNI_CHECK_ENABLED_CONFIG,
            Type.BOOLEAN,
            SNI_CHECK_ENABLED_DEFAULT,
            Importance.LOW,
            SNI_CHECK_ENABLED_DOC
        ).define(
            SNI_HOST_CHECK_ENABLED_CONFIG,
            Type.BOOLEAN,
            SNI_HOST_CHECK_ENABLED_DEFAULT,
            Importance.LOW,
            SNI_HOST_CHECK_ENABLED_DOC
        ).define(
            PREFIX_SNI_CHECK_ENABLED_CONFIG,
            Type.BOOLEAN,
            PREFIX_SNI_CHECK_ENABLED_DEFAULT,
            Importance.LOW,
            PREFIX_SNI_CHECK_ENABLED_DOC
        ).define(
            PREFIX_SNI_PREFIX_CONFIG,
            Type.STRING,
            PREFIX_SNI_PREFIX_DEFAULT,
            Importance.LOW,
            PREFIX_SNI_PREFIX_DOC
        ).define(
            EXPECTED_SNI_HEADERS_CONFIG,
            Type.LIST,
            EXPECTED_SNI_HEADERS_DEFAULT,
            Importance.LOW,
            EXPECTED_SNI_HEADERS_DOC
        ).define(
            REJECT_INVALID_SNI_HEADERS_CONFIG,
            Type.BOOLEAN,
            REJECT_INVALID_SNI_HEADERS_DEFAULT,
            Importance.LOW,
            REJECT_INVALID_SNI_HEADERS_DOC
        ).define(
            LISTENER_PROTOCOL_MAP_CONFIG,
            Type.LIST,
            LISTENER_PROTOCOL_MAP_DEFAULT,
            Importance.LOW,
            LISTENER_PROTOCOL_MAP_DOC
        ).define(
            PROXY_PROTOCOL_ENABLED_CONFIG,
            Type.BOOLEAN,
            PROXY_PROTOCOL_ENABLED_DEFAULT,
            Importance.LOW,
            PROXY_PROTOCOL_ENABLED_DOC
        ).define(
            PROXY_PROTOCOL_ACCEPTED_IP_RANGE_CONFIG,
            Type.STRING,
            PROXY_PROTOCOL_ACCEPTED_IP_RANGE_DEFAULT,
            Importance.LOW,
            PROXY_PROTOCOL_ACCEPTED_IP_RANGE_DOC
        ).define(
            PROXY_PROTOCOL_MAX_HEADER_BYTES_CONFIG,
            Type.INT,
            PROXY_PROTOCOL_MAX_HEADER_BYTES_DEFAULT,
            PROXY_PROTOCOL_MAX_HEADER_BYTES_VALIDATOR,
            Importance.LOW,
            PROXY_PROTOCOL_MAX_HEADER_BYTES_DOC
        ).define(
            NOSNIFF_PROTECTION_ENABLED,
            Type.BOOLEAN,
            NOSNIFF_PROTECTION_ENABLED_DEFAULT,
            Importance.LOW,
            NOSNIFF_PROTECTION_ENABLED_DOC
        ).define(
            HSTS_HEADER_ENABLE_CONFIG,
            Type.BOOLEAN,
            HSTS_HEADER_ENABLE_DEFAULT,
            Importance.LOW,
            HSTS_HEADER_ENABLE_DOC
        ).define(
            SUPPRESS_STACK_TRACE_IN_RESPONSE,
            Type.BOOLEAN,
            SUPPRESS_STACK_TRACE_IN_RESPONSE_DEFAULT,
            Importance.LOW,
            SUPPRESS_STACK_TRACE_IN_RESPONSE_DOC
        ).define(
            MAX_RESPONSE_HEADER_SIZE_CONFIG,
            Type.INT,
            MAX_RESPONSE_HEADER_SIZE_DEFAULT,
            Importance.LOW,
            MAX_RESPONSE_HEADER_SIZE_DOC
        ).define(
            MAX_REQUEST_HEADER_SIZE_CONFIG,
            Type.INT,
            MAX_REQUEST_HEADER_SIZE_DEFAULT,
            Importance.LOW,
            MAX_REQUEST_HEADER_SIZE_DOC
        ).define(
            NETWORK_FORWARDED_REQUEST_ENABLE_CONFIG,
            Type.BOOLEAN,
            NETWORK_FORWARDED_REQUEST_ENABLE_DEAFULT,
            Importance.LOW,
            NETWORK_FORWARDED_REQUEST_ENABLE_DOC
        ).define(
            NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_CONFIG,
            Type.BOOLEAN,
            NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_DEFAULT,
            Importance.LOW,
            NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_DOC
        ).define(
            NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_CONFIG,
            Type.STRING,
            NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_DEFAULT,
            Importance.LOW,
            NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_DOC
        ).define(
            NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_CONFIG,
            Type.INT,
            NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_DEFAULT,
            NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_VALIDATOR,
            Importance.LOW,
            NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_DOC
        ).define(
            RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_CONFIG,
            Type.BOOLEAN,
            RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_DEFAULT,
            Importance.LOW,
            RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_DOC
        ).define(
            DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_CONFIG,
            Type.BOOLEAN,
            DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_DEFAULT,
            Importance.LOW,
            DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_DOC
        );
  }

  private static Time defaultTime = Time.SYSTEM;

  public RestConfig(ConfigDef definition, Map<?, ?> originals, boolean doLog) {
    super(definition, originals, doLog);
    this.doLog = doLog;
    metricsContext = new RestMetricsContext(
            this.getString(METRICS_JMX_PREFIX_CONFIG),
            originalsWithPrefix(METRICS_CONTEXT_PREFIX));
  }

  public RestConfig(ConfigDef definition, Map<?, ?> originals) {
    this(definition, originals, true);
  }

  public RestConfig(ConfigDef definition) {
    this(definition, new TreeMap<>(), false);
  }

  public RestConfig(ConfigDef definition, boolean doLog) {
    this(definition, new TreeMap<>(), doLog);
  }

  public Time getTime() {
    return defaultTime;
  }

  public Map<String, Object> metricsReporterConfig() {
    return originalsWithPrefix(METRICS_REPORTER_CONFIG_PREFIX);
  }

  public RestMetricsContext getMetricsContext() {
    return metricsContext;
  }

  public boolean getDoLog() {
    return doLog;
  }

  public static void validateHttpResponseHeaderConfig(String config) {
    try {
      // validate format
      String[] configTokens = config.trim().split("\\s+", 2);
      if (configTokens.length != 2) {
        throw new ConfigException(String.format("Invalid format of header config \"%s\". "
                + "Expected: \"[ation] [header name]:[header value]\"", config));
      }

      // validate action
      String method = configTokens[0].trim();
      validateHeaderConfigAction(method.toLowerCase());

      // validate header name and header value pair
      String header = configTokens[1];
      // only split on the first colon so header values may contain colons
      String[] headerTokens = header.trim().split(":", 2);
      if (headerTokens.length != 2) {
        throw new ConfigException(
                String.format("Invalid format of header name and header value pair \"%s\". "
                + "Expected: \"[header name]:[header value]\"", header));
      }

      // validate header name
      String headerName = headerTokens[0].trim();
      if (headerName.contains(" ")) {
        throw new ConfigException(String.format("Invalid header name \"%s\". "
                + "The \"[header name]\" cannot contain whitespace", headerName));
      }
    } catch (ArrayIndexOutOfBoundsException e) {
      throw new ConfigException(String.format("Invalid header config \"%s\".", config), e);
    }
  }

  private static void validateHeaderConfigAction(String action) {
    /**
     * The following actions are defined following link.
     * {@link https://www.eclipse.org/jetty/documentation/current/header-filter.html}
     **/
    if (!Arrays.asList("set", "add", "setDate", "addDate")
            .stream()
            .anyMatch(action::equalsIgnoreCase)) {
      throw new ConfigException(String.format("Invalid header config action: \"%s\". "
              + "The action need be one of [\"set\", \"add\", \"setDate\", \"addDate\"]", action));
    }
  }

  public final boolean isDosFilterEnabled() {
    return getBoolean(DOS_FILTER_ENABLED_CONFIG);
  }

  public final int getDosFilterMaxRequestsPerConnectionPerSec() {
    return getInt(DOS_FILTER_MAX_REQUESTS_PER_CONNECTION_PER_SEC_CONFIG);
  }

  public final int getDosFilterMaxRequestsGlobalPerSec() {
    return getInt(DOS_FILTER_MAX_REQUESTS_PER_SEC_CONFIG);
  }

  public final Duration getDosFilterDelayMs() {
    return Duration.ofMillis(getLong(DOS_FILTER_DELAY_MS_CONFIG));
  }

  public final Duration getDosFilterMaxWaitMs() {
    return Duration.ofMillis(getLong(DOS_FILTER_MAX_WAIT_MS_CONFIG));
  }

  public final int getDosFilterThrottledRequests() {
    return getInt(DOS_FILTER_THROTTLED_REQUESTS_CONFIG);
  }

  public final Duration getDosFilterThrottleMs() {
    return Duration.ofMillis(getLong(DOS_FILTER_THROTTLE_MS_CONFIG));
  }

  public final Duration getDosFilterMaxRequestMs() {
    return Duration.ofMillis(getLong(DOS_FILTER_MAX_REQUEST_MS_CONFIG));
  }

  public final Duration getDosFilterMaxIdleTrackerMs() {
    return Duration.ofMillis(getLong(DOS_FILTER_MAX_IDLE_TRACKER_MS_CONFIG));
  }

  public final boolean getDosFilterInsertHeaders() {
    return getBoolean(DOS_FILTER_INSERT_HEADERS_CONFIG);
  }

  public final List<String> getDosFilterIpWhitelist() {
    return getList(DOS_FILTER_IP_WHITELIST_CONFIG);
  }

  public final boolean getDosFilterManagedAttr() {
    return getBoolean(DOS_FILTER_MANAGED_ATTR_CONFIG);
  }

  public final boolean isDosFilterTenantEnabled() {
    return getBoolean(DOS_FILTER_TENANT_ENABLED_CONFIG);
  }

  public final int getDosFilterTenantMaxRequestsPerSec() {
    return getInt(DOS_FILTER_TENANT_MAX_REQUESTS_PER_SEC_CONFIG);
  }

  public final boolean isDosFilterTenantDryRunEnabled() {
    return getBoolean(DOS_FILTER_TENANT_DRY_RUN_ENABLED_CONFIG);
  }

  public final int getServerConnectionLimit() {
    return getInt(SERVER_CONNECTION_LIMIT);
  }

  public final int getConnectorConnectionLimit() {
    return getInt(CONNECTOR_CONNECTION_LIMIT);
  }

  public final boolean getSuppressStackTraceInResponse() {
    return getBoolean(SUPPRESS_STACK_TRACE_IN_RESPONSE);
  }

  public final boolean getReturn429InsteadOf500ForJettyResponseErrors() {
    return getBoolean(RETURN_429_INSTEAD_OF_500_FOR_JETTY_RESPONSE_ERRORS_CONFIG);
  }

  public final boolean getDisableResponseSizeMetricsCollection() {
    return getBoolean(DISABLE_RESPONSE_SIZE_METRICS_COLLECTION_CONFIG);
  }

  public final List<NamedURI> getListeners() {
    return parseListeners(
        getList(RestConfig.LISTENERS_CONFIG),
        getListenerProtocolMap(),
        getInt(RestConfig.PORT_CONFIG),
        SUPPORTED_URI_SCHEMES,
        "http");
  }

  public final SslConfig getBaseSslConfig() {
    return new SslConfig(this);
  }

  /**
   * Returns a new RestConfig object that is scoped to the given listener.
   * The new config will contain all the properties of the original config,
   * with overrides for the listener-specific properties that are
   * prefixed with "listener.name.name.".
   * Unnamed https listeners will be scoped to the default
   * 'listener.name.https.'.
   * @param listener the listener to scope the config to
   * @return a new RestConfig object that is scoped to the given listener
   */
  RestConfig getListenerScopedConfig(NamedURI listener) {
    if (listener.getName() == null && !listener.getUri().getScheme().equals("https")) {
      return this;
    }
    String prefix =
        "listener.name." + Optional.ofNullable(listener.getName()).orElse("https") + ".";

    Map<String, Object> originalsMap = originals();
    Map<String, Object> overridden = new HashMap<>(originalsMap);
    overridden.putAll(filterByAndStripPrefix(originalsMap, prefix));

    return new RestConfig(baseConfigDef(), overridden, doLog);
  }

  private SslConfig getSslConfig(NamedURI listener) {
    String prefix =
        "listener.name." + Optional.ofNullable(listener.getName()).orElse("https") + ".";

    Map<String, Object> overridden = originals();
    overridden.putAll(filterByAndStripPrefix(originals(), prefix));

    return new SslConfig(new RestConfig(baseConfigDef(), overridden, doLog));
  }

  public final Map<NamedURI, SslConfig> getSslConfigs() {
    return getListeners().stream()
        .filter(listener -> listener.getUri().getScheme().equals("https"))
        .collect(toImmutableMap(Function.identity(), this::getSslConfig));
  }

  public final Map<String, String> getMap(String propertyName) {
    List<String> list = getList(propertyName);
    Map<String, String> map = new HashMap<>();
    for (String entry : list) {
      String[] keyValue = entry.split("\\s*:\\s*", -1);
      if (keyValue.length != 2) {
        throw new ConfigException("Map entry should have form <key>:<value>");
      }
      if (keyValue[0].isEmpty()) {
        throw new ConfigException(
            "Entry '" + entry + "' in " + propertyName + " does not specify a key");
      }
      if (map.containsKey(keyValue[0])) {
        throw new ConfigException(
            "Entry '" + keyValue[0] + "' was specified more than once in " + propertyName);
      }
      map.put(keyValue[0], keyValue[1]);
    }
    return map;
  }

  static List<NamedURI> parseListeners(
      List<String> listeners,
      Map<String,String> listenerProtocolMap,
      int deprecatedPort,
      List<String> supportedSchemes,
      String defaultScheme) {

    // handle deprecated case, using PORT_CONFIG.
    // TODO: remove this when `PORT_CONFIG` is deprecated, because LISTENER_CONFIG
    // will have a default value which includes the default port.
    if (listeners.isEmpty() || listeners.get(0).isEmpty()) {
      listeners = singletonList(defaultScheme + "://0.0.0.0:" + deprecatedPort);
    }

    List<NamedURI> uris = listeners.stream()
        .map(listener -> constructNamedURI(listener, listenerProtocolMap, supportedSchemes))
        .collect(Collectors.toList());
    List<NamedURI> namedUris =
        uris.stream().filter(uri -> uri.getName() != null).collect(Collectors.toList());

    if (namedUris.stream().map(NamedURI::getName).distinct().count() != namedUris.size()) {
      throw new ConfigException(
          "More than one listener was specified with same name. Listener names must be unique.");
    }

    return uris;
  }

  private static NamedURI constructNamedURI(
      String listener, Map<String,String> listenerProtocolMap, List<String> supportedSchemes) {
    URI uri;
    try {
      uri = new URI(listener);
    } catch (URISyntaxException e) {
      throw new ConfigException(
          "Listener '" + listener + "' is not a valid URI: " + e.getMessage());
    }
    if (uri.getPort() == -1) {
      throw new ConfigException(
          "Listener '" + listener + "' must specify a port.");
    }
    if (supportedSchemes.contains(uri.getScheme())) {
      return new NamedURI(uri, null); // unnamed.
    }
    String uriName = uri.getScheme().toLowerCase();
    String protocol = listenerProtocolMap.get(uriName);
    if (protocol == null) {
      throw new ConfigException(
          "Listener '" + uri + "' has an unsupported scheme '" + uri.getScheme() + "'");
    }
    try {
      return new NamedURI(
          UriBuilder.fromUri(listener).scheme(protocol).build(),
          uriName);
    } catch (UriBuilderException e) {
      throw new ConfigException(
          "Listener '" + listener + "' with protocol '" + protocol + "' is not a valid URI.");
    }
  }

  public final Map<String, String> getListenerProtocolMap() {
    Map<String, String> result = getMap(LISTENER_PROTOCOL_MAP_CONFIG)
        .entrySet()
        .stream()
        .collect(Collectors.toMap(
            e -> e.getKey().toLowerCase(),
            e -> e.getValue().toLowerCase()));
    for (Map.Entry<String, String> entry : result.entrySet()) {
      if (!SUPPORTED_URI_SCHEMES.contains(entry.getValue())) {
        throw new ConfigException(
            "Listener '" + entry.getKey()
            + "' specifies an unsupported protocol: " + entry.getValue());
      }
      if (SUPPORTED_URI_SCHEMES.contains(entry.getKey())) {
        // forbid http:https and https:http
        if (!entry.getKey().equals(entry.getValue())) {
          throw new ConfigException(
              "Listener name '" + entry.getKey() + "' is a supported protocol, so the "
              + "corresponding protocol specified in "
              + LISTENER_PROTOCOL_MAP_CONFIG + " must be '" + entry.getKey() + "'");
        }
      }
    }
    return result;
  }

  public final boolean getNetworkTrafficRateLimitEnable() {
    return getBoolean(NETWORK_TRAFFIC_RATE_LIMIT_ENABLE_CONFIG);
  }

  public final NetworkTrafficRateLimitBackend getNetworkTrafficRateLimitBackend() {
    return NetworkTrafficRateLimitBackend.valueOf(
        getString(NETWORK_TRAFFIC_RATE_LIMIT_BACKEND_CONFIG).toUpperCase());
  }

  public final int getNetworkTrafficRateLimitBytesPerSec() {
    return getInt(NETWORK_TRAFFIC_RATE_LIMIT_BYTES_PER_SEC_CONFIG);
  }

  public final boolean getSniCheckEnable() {
    return getBoolean(SNI_CHECK_ENABLED_CONFIG);
  }

  public final boolean getSniHostCheckEnable() {
    return getBoolean(SNI_HOST_CHECK_ENABLED_CONFIG);
  }

  public final boolean getPrefixSniCheckEnable() {
    return getBoolean(PREFIX_SNI_CHECK_ENABLED_CONFIG);
  }

  public final String getPrefixSniPrefix() {
    return getString(PREFIX_SNI_PREFIX_CONFIG);
  }

  public final List<String> getExpectedSniHeaders() {
    return getList(EXPECTED_SNI_HEADERS_CONFIG);
  }

  public final boolean getRejectInvalidSniHeaders() {
    return getBoolean(REJECT_INVALID_SNI_HEADERS_CONFIG);
  }

  /**
   * <p>A helper method for extracting multi-instance application configuration,
   * specified via property names of the form PREFIX[.LISTENER_NAME].PROPERTY.</p>
   *
   * <p>Returns either a single configuration instance with key "" which should be
   * used to construct an application instance bound to all listeners or one or
   * more named configuration instances which should be used to create
   * application instances bound to the corresponding named connector(s).
   * LISTENER_NAME is case insensitive.</p>
   *
   * <p>Examples:</p>
   *
   * <p><pre>
   * listeners=A://1.2.3.4:5000,B://6.7.8.9:4000,C://2.2.2.2:3000
   *  my.config.prefix.foo=1
   *  my.config.prefix.bar=2
   *  my.config.prefix.B.bar=3
   * Result:
   *  ConfigException: if any property is specified for a specific listener, it is not
   *  valid to also specify a property without the listener qualified.
   * </pre></p>
   *
   * <p><pre>
   * listeners=A://1.2.3.4:5000,B://6.7.8.9:0
   *  my.config.prefix.B.foo=1
   *  my.config.prefix.B.bar=2
   * Result:
   *  instance on B:
   *   foo=1
   *   bar=2
   * </pre></p>
   *
   * <p><pre>
   * listeners=A://1.2.3.4:5000,B://6.7.8.9:0
   *  my.config.prefix.foo=1
   *  my.config.prefix.bar=2
   * Result:
   *  instance on all interfaces (A + B):
   *   foo=1
   *   bar=2
   * </pre></p>
   *
   * <p><pre>
   * listeners=A://1.2.3.4:5000,B://6.7.8.9:0
   *  (no prefixed config)
   * Result:
   *  instance on all interfaces (A + B):
   *   (empty config)
   * </pre></p>
   */
  public static Map<String, Map<String, Object>> getInstanceConfig(
      String configPrefix,
      Set<String> listenerNames,
      Map<String, ?> originals) {

    Map<String, Map<String, Object>> grouped =
        getPrefixedConfigGroupedByListener(configPrefix, listenerNames, originals);

    if (grouped.size() == 1) {
      return grouped;
    }

    if (grouped.containsKey("")) {
      // In the future, we might choose to relax this constraint to allow more
      // convenient configuration in some scenarios. However, that will require
      // decisions on behavior, and for the user to consult the manual to understand
      // what these are.
      throw new ConfigException(
          "Some configuration properties prefixed by '" + configPrefix + "' specify a "
          + "listener name, others don't. Either all or none of these properties must "
          + "specify a listener name.");
    }

    return grouped;
  }

  static Map<String, Map<String, Object>> getPrefixedConfigGroupedByListener(
      String configPrefix,
      Set<String> listenerNames,
      Map<String, ?> originals) {
    Map<String, Map<String, Object>> grouped = new HashMap<>();
    for (String listenerName : listenerNames) {
      String prefix = configPrefix + listenerName.toLowerCase() + ".";
      Map<String, Object> prefixedConfigs = filterByAndStripPrefix(originals, prefix);
      if (!prefixedConfigs.isEmpty()) {
        grouped.put(listenerName, prefixedConfigs);
      }
    }
    if (grouped.isEmpty()) {
      grouped.put("", filterByAndStripPrefix(originals, configPrefix));
    }
    return grouped;
  }

  protected static HashMap<String, Object> filterByAndStripPrefix(
      Map<String, ?> configuration, String prefix) {
    HashMap<String, Object> stripped = new HashMap<>();
    for (Map.Entry<String, ?> entry : configuration.entrySet()) {
      if (entry.getKey().toLowerCase().startsWith(prefix)) {
        stripped.put(entry.getKey().substring(prefix.length()), entry.getValue());
      }
    }
    return stripped;
  }

  public static boolean getBooleanOrDefault(
      Map<String, ?> configs, String configKey, boolean defaultValue) {
    boolean configValue = defaultValue;
    if (configKey != null && configs != null) {
      Object value = configs.get(configKey);
      if (value instanceof Boolean) {
        configValue = (boolean) value;
      } else if (value instanceof String) {
        configValue = Boolean.parseBoolean((String) value);
      }
    }
    return configValue;
  }

  public static boolean getBooleanOrDefault(
      Properties props, String configKey, boolean defaultValue) {
    boolean configValue = defaultValue;
    if (configKey != null && props != null) {
      Object value = props.get(configKey);
      if (value instanceof Boolean) {
        configValue = (boolean) value;
      } else if (value instanceof String) {
        configValue = Boolean.parseBoolean((String) value);
      }
    }
    return configValue;
  }
}
