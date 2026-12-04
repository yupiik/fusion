---
name: fusion-kubernetes-client
description: Fusion `fusion-kubernetes-client` - Lightweight Kubernetes client based on the JDK HTTP client (in-cluster and kubeconfig support). Use when working on or integrating this module, or
  when a task touches its annotations, entry points or configuration.
---

# fusion-kubernetes-client

Lightweight Kubernetes client based on the JDK HTTP client (in-cluster and kubeconfig support).

# Fusion :: HTTP Client Parent :: Kubernetes Client (`fusion-kubernetes-client`)

Lightweight Kubernetes client based on the JDK HTTP client (in-cluster and kubeconfig support).

An `HttpClient` facade preconfigured for the Kubernetes API server: in-cluster token/CA handling, kubeconfig
support, and websocket helpers. JSON payloads are handled by the caller (typically with `fusion-json`).

## Entry points

- `io.yupiik.fusion.kubernetes.client.KubernetesClient`: the client (implements `HttpClient`).
- `io.yupiik.fusion.kubernetes.client.KubernetesClientConfiguration`: token/certificates/API base configuration.
- `io.yupiik.fusion.kubernetes.client.WebSocketBuilderDelegate`: websocket support (exec/watch style usage).

## Module rules

- Keep it reflectionless and dependency-light: it must stay usable in GraalVM native operators.
- Token and certificates are refreshed from files: preserve that behavior for in-cluster long-running processes.

- Apply the selected kubeconfig cluster's `proxy-url` to a construction-local configuration copy, before
  `clientCustomizer`, so explicit customization wins; never reconfigure a supplied `HttpClient`.
- HTTP proxies default to port `80`; SOCKS5 proxies default to `1080` and use `fusion-socks5-bridge`
  (lazy loopback HTTP proxy, SOCKS5 TCP CONNECT, remote DNS, no-auth or username/password).
- SOCKS5 credentials belong only in the SOCKS5 handshake, never HTTP headers; keep HTTP proxy
  `Proxy-Authorization` handling separate and preserve Kubernetes bearer authentication.
- Closing the Kubernetes client must close its owned bridge, including cleanup on construction failure.
- Document the trusted-local-process assumption of the loopback listener and cleartext SOCKS5 authentication
  on the connection to the proxy; do not claim GSSAPI, BIND, UDP, or plain HTTP proxy connection reuse.



## Working in this module

- Build it: `mvn install -pl fusion-httpclient-parent/fusion-kubernetes-client -am` (from the repository root).
- The root [AGENTS.md](/AGENTS.md) holds the global rules: reflectionless design, license headers, parallel JUnit 5 tests, ASCII-only.



## Skill relationship

This is the module-specific skill. For the cross-cutting Fusion mechanics (dependency triad, compile-time
annotation processing, writing `@Command` CLI beans, testing helpers, documentation) load the corresponding
concept skills: `fusion-project-setup`, `fusion-annotation-processing`, `fusion-cli`, `fusion-testing`,
`fusion-documentation`.
<!-- generated from fusion-build-internal agents/skills/module/SKILL.md - do not edit -->
