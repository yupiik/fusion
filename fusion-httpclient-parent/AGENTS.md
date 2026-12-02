<!--
  GENERATED FILE - DO NOT EDIT.
  Template: fusion-build-internal/src/main/resources/agents/module/fusion-httpclient-parent.md
  Refresh with: mvn install -pl fusion-build-internal (any full build does it too).
-->
# Fusion :: HTTP Client Parent (`fusion-httpclient-parent`)

Parent of the Fusion HTTP client extensions.

Aggregator pom only, no code. See the children guides:

- [fusion-httpclient](fusion-httpclient/AGENTS.md): extended `java.net.http` client.
- [fusion-kubernetes-client](fusion-kubernetes-client/AGENTS.md): lightweight Kubernetes client.
- [fusion-socks5-bridge](fusion-socks5-bridge/AGENTS.md): standalone Java 17 loopback HTTP-to-SOCKS5 bridge,
  with no third-party runtime dependencies; also used by the Kubernetes client for kubeconfig SOCKS5 proxies.



## Working in this module

- Build it: `mvn install -pl fusion-httpclient-parent -am` (from the repository root).
- The root [AGENTS.md](/AGENTS.md) holds the global rules: reflectionless design, license headers, parallel JUnit 5 tests, ASCII-only.

