<!--
  GENERATED FILE - DO NOT EDIT.
  Template: fusion-build-internal/src/main/resources/agents/module/fusion-socks5-bridge.md
  Refresh with: mvn install -pl fusion-build-internal (any full build does it too).
-->
# Fusion :: SOCKS5 Bridge (`fusion-socks5-bridge`)

Dependency-free Java 17 loopback HTTP to SOCKS5 bridge.

Standalone Java 17 HTTP-to-SOCKS5 bridge under `fusion-httpclient-parent`, with no third-party runtime
dependencies and no requirement for the Fusion container, extended HTTP client, or Kubernetes client.

## Entry points

- `io.yupiik.fusion.socks5.bridge.api.Socks5Bridge(URI)`: construct from a `socks5://` URI (default port `1080`).
- `proxySelector()`: use with an HTTP client builder to route through a lazy loopback HTTP proxy.
- `AutoCloseable.close()`: release the owned listener and connections; the owner must manage the bridge lifecycle.
- User documentation: `fusion-documentation/src/main/minisite/content/socks5-bridge.adoc`.

## Module rules

- Preserve the Java 17 baseline, standalone usage, and absence of third-party runtime dependencies.
- Forward via SOCKS5 TCP CONNECT with remote destination DNS resolution; support no-auth and username/password.
- Keep SOCKS5 credentials in the SOCKS5 handshake, never HTTP headers, logs, or diagnostics.
- Bind the lazy listener only to loopback; it assumes trusted local processes and is not a local-user authentication boundary.
- SOCKS5 username/password authentication is cleartext on the proxy connection; do not imply destination TLS protects it.
- HTTP/HTTPS/WS/WSS are the intended traffic scope; do not promise plain HTTP proxy connection reuse after a response.
- Do not claim GSSAPI, BIND, or UDP support.
- Keep lifecycle ownership explicit, including failure cleanup and closing active connections.
- Test observable forwarding, remote DNS, authentication, and cleanup with loopback fixtures and ephemeral ports,
  without relying on external proxies or networks.



## Working in this module

- Build it: `mvn install -pl fusion-httpclient-parent/fusion-socks5-bridge -am` (from the repository root).
- The root [AGENTS.md](/AGENTS.md) holds the global rules: reflectionless design, license headers, parallel JUnit 5 tests, ASCII-only.
