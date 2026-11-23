# TorProxy vendored engine

Upstream: https://github.com/tun2proxy/tun2proxy
Base commit: 70c8d63e7a50874752864056395ef94aa8a7e35f
Base version: 0.7.19
TorProxy patch identity: torproxy.1

The upstream MIT license is retained in LICENSE. This directory contains the
library's source, manifest, build script, README and license; upstream CI and
release artifacts are not part of this dependency.

Changes:
- HTTP Basic uses raw username/password UTF-8 bytes, avoiding UserKey Display's
  percent encoding.
- Safe, bounded HTTP response parsing and errors for unsupported auth challenges.
- Explicit application UDP drop before upstream handlers and session accounting.
- Local virtual DNS over UDP and framed TCP; correct NODATA for AAAA/HTTPS
  questions with the IPv4 fake pool.
- Persistent DNS-over-TCP frame buffering for split or coalesced reads.
- Connection and proxy handshake timeouts.
- Deliver tunnel bytes received alongside a CONNECT response.
- Numeric IPv6 proxy endpoint parsing.
- Constant traffic callback interval and per-session traffic totals.
- Build identity pinned to this source; Windows-host Android cross-compiles do
  not attempt to copy the Windows wintun DLL.
- Host regression tests embedded in the changed modules.
