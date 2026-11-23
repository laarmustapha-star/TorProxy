# tun2proxy patch ledger

Pinned target version: **v0.7.19**

## Required production patch themes

1. **Android VpnService socket bypass**
   - Before every outbound proxy or DNS socket connect, the raw socket fd must be handed back to Java so `VpnService.protect(fd)` can be called.
   - Connection attempts must abort if protection fails.

2. **Stable adapter ABI**
   - Keep the JNI-facing ABI stable so the Java app layer does not depend on upstream symbol names.

3. **Log and stats forwarding**
   - Forward meaningful state/log/stats callbacks into the Java app layer without exposing credentials.

## Temporary note

The container session could not vendor the full upstream source tree directly into this package, so the native adapter remains staged rather than fully wired. Final completion on a dev machine should replace any temporary git dependency with a vendored path dependency and record the exact commit hash here.
