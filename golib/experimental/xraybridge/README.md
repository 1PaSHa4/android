# Experimental net-merge VPN Android alpha

The separate ARM64 debug APK is built using `-PexperimentalVpn=true`. It has package ID `org.netmerge.android.vpn.experimental`, uses a single native library with two explicit modes. Merge Only uses the direct net-merge transport; Merge + VPN uses Xray. The mode is fixed for each session and defaults to Merge + VPN. No automatic fallback. The original build remains available. See the CI artifact `experimental-vpn-apk`.

- Xray v26.11.9 pinned by commit; [upstream source and MPL-2.0 license](https://github.com/XTLS/Xray-core/tree/676eaf66f8f05d4d558ee7a74b4736623d3feeb9).
- Import a supported VLESS/REALITY TCP share link and explicitly supply the trusted endpoint IP. Profiles are encrypted locally using Android Keystore.
- Select app exclusions only if intentional; they bypass the VPN. The VPN application's own UID is excluded for transport sockets.
- Both IPv4 and IPv6 routes are requested, or startup fails. DNS is carried through TUN; live DNS/IPv6 leakage tests are pending.
- A started TUN or successful endpoint TCP probe is not proof of remote authentication. UDP packets above 2048 bytes are rejected. UDP write deadlines are not implemented.
- No automatic fallback to direct mode. Merge Only does not encrypt traffic through a remote VPN. If Android tears the VPN down, ordinary traffic may resume unless the system's always-on/block-without-VPN setting is configured. This is not a verified kill switch.
- Only synthetic tests have run so far; do not use for sensitive traffic until real VPN, network switching and leak tests pass. No SOTA subscription import yet.
- Do not send credentials to CI, GitHub issues, logs, or the repository. Debug APK signing may differ between CI runs; uninstalling clears saved settings.

Before distributing a release, audit and package the dependency notices and license obligations.

## Direct baseline benchmark (schema 3)

Method references: https://software.es.net/iperf/invoking.html and https://github.com/cloudflare/speedtest. This is a custom HTTP experiment, not an iperf3 or official Cloudflare score. Each group runs four independent workers per network, with a shared two-second warmup and ten-second measurement window per direction. Workers replenish their own requests until the deadline; no network waits for a fixed byte quota on another network. Download counts received bytes during the common window; upload counts only successful HTTP requests begun and completed in that window, so is a conservative application-goodput metric, not receiver-side TCP throughput. One-second bins, loaded HTTPS latency, errors and cap hits are exported. Maximum 40 requests per worker per direction; a cap hit invalidates the unconstrained comparison. Stop all VPNs first. All test traffic goes to Cloudflare; no automatic runs. This does not exercise the TUN, since the app UID is excluded. A separate test UID or an explicit local engine ingress is necessary for that comparison. Live Android validation is pending.

Transient I/O and selected HTTP failures now receive at most three consecutive retries with bounded backoff. TLS failures, HTTP 429 and responses asking for Retry-After are not retried. Exports include sanitized failure categories, retry attempts, early worker stops and probe failures. An error-bearing or capped measurement is still marked incomplete. Maximum full-run payload is 9.6 GB (excluding protocol overhead). Retry policy has JVM unit tests; live HTTP behavior still requires device validation.
