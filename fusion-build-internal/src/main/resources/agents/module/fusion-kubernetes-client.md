# {{{name}}} (`{{{artifactId}}}`)

{{{description}}}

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

{{{footer}}}
