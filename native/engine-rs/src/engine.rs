use std::ffi::c_void;
use std::net::{IpAddr, ToSocketAddrs};
use std::sync::Arc;
use std::thread::{self, JoinHandle};

use android_logger::Config;
use jni::objects::{GlobalRef, JObject, JValue};
use jni::{JNIEnv, JavaVM};
use log::LevelFilter;
use serde::Deserialize;
use tun2proxy::{
    ArgDns, ArgProxy, ArgVerbosity, Args, CancellationToken, TrafficStatus, UserKey,
    general_run_async, tun2proxy_set_traffic_status_callback,
};

pub const ENGINE_VERSION: &str = "proxyengine/0.4.0 + tun2proxy/0.7.19-torproxy.1";

#[derive(Default, Deserialize)]
pub struct EngineConfigWire {
    #[serde(default, rename = "traceSession")]
    pub trace_session: i64,
    #[serde(rename = "proxyUrl")]
    pub proxy_url: String,
    #[serde(rename = "proxyScheme")]
    pub proxy_scheme: Option<String>,
    #[serde(rename = "requireProxyTls", default)]
    pub require_proxy_tls: bool,
    #[serde(rename = "proxyHost")]
    pub proxy_host: Option<String>,
    #[serde(default, rename = "proxyTlsServerName")]
    pub proxy_tls_server_name: Option<String>,
    #[serde(rename = "proxyTlsFingerprint", default)]
    pub proxy_tls_fingerprint: Option<String>,
    #[serde(rename = "proxyPort")]
    pub proxy_port: Option<u16>,
    #[serde(rename = "authEnabled")]
    pub auth_enabled: Option<bool>,
    #[serde(rename = "proxyUsername")]
    pub proxy_username: Option<String>,
    #[serde(rename = "proxyPassword")]
    pub proxy_password: Option<String>,
    #[serde(rename = "compatProfile")]
    pub compat_profile: Option<String>,
    #[serde(rename = "udpPolicy")]
    pub udp_policy: Option<String>,
    #[serde(rename = "udpgwServer")]
    pub udpgw_server: Option<String>,
    #[serde(rename = "udpgwConnections")]
    pub udpgw_connections: Option<usize>,
    #[serde(rename = "udpgwKeepaliveSeconds")]
    pub udpgw_keepalive_seconds: Option<u64>,
    #[serde(rename = "dnsMode")]
    pub dns_mode: String,
    #[serde(rename = "dnsResolver")]
    pub dns_resolver: String,
    pub mtu: u16,
    #[serde(rename = "connectTimeoutMs")]
    pub connect_timeout_ms: u64,
    #[serde(rename = "tcpTimeoutMs")]
    pub tcp_timeout_ms: u64,
    #[serde(rename = "logLevel")]
    pub log_level: String,
    #[serde(rename = "ipv6Enabled", default)]
    pub ipv6_enabled: bool,
}

struct CallbackBridge {
    vm: JavaVM,
    callback: GlobalRef,
}

impl CallbackBridge {
    fn with_env<F>(&self, f: F)
    where
        F: FnOnce(&mut JNIEnv<'_>, &JObject<'_>),
    {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        let obj = self.callback.as_obj();
        f(&mut env, obj);
    }

    pub fn on_state_changed(&self, state: i32, detail: &str) {
        self.with_env(|env, obj| {
            let Ok(detail_string) = env.new_string(detail) else {
                return;
            };
            let detail_obj = JObject::from(detail_string);
            let _ = env.call_method(
                obj,
                "onStateChanged",
                "(ILjava/lang/String;)V",
                &[JValue::Int(state), JValue::Object(&detail_obj)],
            );
        });
    }

    pub fn on_stats(&self, tx_bytes: u64, rx_bytes: u64) {
        self.with_env(|env, obj| {
            let _ = env.call_method(
                obj,
                "onStats",
                "(JJ)V",
                &[JValue::Long(tx_bytes as i64), JValue::Long(rx_bytes as i64)],
            );
        });
    }

    pub fn on_log(&self, level: i32, message: &str) {
        self.with_env(|env, obj| {
            let Ok(message_string) = env.new_string(message) else {
                return;
            };
            let message_obj = JObject::from(message_string);
            let _ = env.call_method(
                obj,
                "onLog",
                "(ILjava/lang/String;)V",
                &[JValue::Int(level), JValue::Object(&message_obj)],
            );
        });
    }
}

struct WorkerControl {
    sid: i64,
    cancellation: CancellationToken,
    join: JoinHandle<()>,
}

pub struct EngineHandle {
    bridge: Arc<CallbackBridge>,
    worker: Option<WorkerControl>,
}

impl EngineHandle {
    pub fn new(vm: JavaVM, callback: GlobalRef) -> Self {
        android_logger::init_once(
            Config::default()
                .with_tag("proxyengine")
                .with_max_level(LevelFilter::Trace),
        );

        Self {
            bridge: Arc::new(CallbackBridge { vm, callback }),
            worker: None,
        }
    }

    pub fn start(&mut self, tun_fd: i32, config_json: &str) -> i32 {
        if self.worker.is_some() {
            self.bridge.on_log(1, "Engine already running");
            return -104;
        }

        let parsed = match serde_json::from_str::<EngineConfigWire>(config_json) {
            Ok(value) => value,
            Err(err) => {
                self.bridge.on_log(1, &format!("Invalid engine config: {err}"));
                return -103;
            }
        };

        let proxy_url = build_proxy_url(&parsed);
        let sid = parsed.trace_session;
        log::info!("TPTRACE sid={sid} PROXY_RESOLVE_BEGIN");
        let proxy_result = build_proxy_arg(&parsed, proxy_url.as_str());
        log::info!("TPTRACE sid={sid} PROXY_RESOLVE_END ok={}", proxy_result.is_ok());
        let proxy = match proxy_result {
            Ok(value) => value,
            Err(message) => {
                self.bridge.on_log(1, &message);
                return -105;
            }
        };

        let is_http = proxy.proxy_type == tun2proxy::ProxyType::Http;
        log::info!("TPTRACE sid={sid} RELAY_CONFIG_BEGIN");
        let udpgw_addr = match if is_http { None } else { parsed.udpgw_server.as_deref().map(str::trim) } {
            Some("") | None => None,
            Some(raw) => match raw.to_socket_addrs().ok().and_then(|mut addresses| addresses.next()) {
                Some(value) if value.port() > 0 => Some(value),
                _ => {
                    self.bridge.on_log(1, &format!("Invalid UDP relay server: {raw}"));
                    return -107;
                }
            },
        };

        log::info!("TPTRACE sid={sid} RELAY_CONFIG_END");
        let dns_addr = match parse_dns_ip(&parsed.dns_resolver) {
            Ok(value) => value,
            Err(message) => {
                self.bridge.on_log(1, &message);
                return -106;
            }
        };

        let requested_dns_mode = match parsed.dns_mode.trim().to_ascii_lowercase().as_str() {
            "virtual" => ArgDns::Virtual,
            "direct" => ArgDns::Direct,
            _ => ArgDns::OverTcp,
        };

        let udp_policy = parsed
            .udp_policy
            .as_deref()
            .unwrap_or("proxy")
            .trim()
            .to_ascii_lowercase();
        let compat_profile = parsed.compat_profile.as_deref().unwrap_or("generic");
        if !matches!(udp_policy.as_str(), "proxy" | "drop" | "udpgw")
            || (!is_http && udp_policy == "udpgw" && udpgw_addr.is_none()) {
            self.bridge.on_log(1, "Invalid UDP policy or missing UDP relay endpoint");
            return -107;
        }
        let use_udpgw = !parsed.require_proxy_tls && !is_http && udp_policy == "udpgw";
        let tcp_only_mode = parsed.require_proxy_tls || is_http || udp_policy == "drop";

        // HTTP DNS is answered locally; CONNECT sends the mapped domain to the
        // upstream proxy. Never try to send DNS UDP or CONNECT to port 53 over HTTP.
        let dns_mode = if parsed.require_proxy_tls || is_http { ArgDns::Virtual } else { requested_dns_mode };

        let verbosity = match parsed.log_level.trim().to_ascii_lowercase().as_str() {
            "trace" => ArgVerbosity::Trace,
            "debug" => ArgVerbosity::Debug,
            "warn" => ArgVerbosity::Warn,
            "error" => ArgVerbosity::Error,
            "off" => ArgVerbosity::Off,
            _ => ArgVerbosity::Info,
        };

        let tcp_timeout_secs = std::cmp::max(1, parsed.tcp_timeout_ms.div_ceil(1000) as u64);
        log::set_max_level(verbosity.into());

        let mut args = Args::default();
        args.proxy(proxy)
            .tun_fd(Some(tun_fd))
            .close_fd_on_drop(false)
            .dns(dns_mode)
            .dns_addr(dns_addr)
            .verbosity(verbosity)
            .setup(false);
        args.tcp_timeout = tcp_timeout_secs;
        args.udp_timeout = 10;
        args.udp_drop = tcp_only_mode;
        args.connect_timeout = parsed.connect_timeout_ms.div_ceil(1000).max(1);
        args.ipv6_enabled = parsed.ipv6_enabled;
        if parsed.require_proxy_tls {
            let host = parsed.proxy_tls_server_name.as_deref()
                .map(str::trim).filter(|name| !name.is_empty())
                .or(parsed.proxy_host.as_deref()).unwrap_or("").trim();
            let host = host.strip_prefix('[').and_then(|h| h.strip_suffix(']')).unwrap_or(host);
            if host.is_empty() {
                self.bridge.on_log(1, "TLS requires a configured proxy hostname");
                return -105;
            }
            args.proxy_tls_name = Some(host.to_owned());
            args.proxy_tls_fingerprint = parsed.proxy_tls_fingerprint.clone();
        }
        if use_udpgw {
            let addr = udpgw_addr.expect("UDPGW endpoint validated above");
            args.udpgw_server(addr);
            args.udpgw_connections(parsed.udpgw_connections.unwrap_or(5));
            args.udpgw_keepalive = Some(parsed.udpgw_keepalive_seconds.unwrap_or(30));
        }

        let cancellation = CancellationToken::new();
        let bridge = self.bridge.clone();
        // First argument is the reporting interval, not a callback identifier.
        let callback_interval_seconds = 1;
        let traffic_ctx = Arc::into_raw(self.bridge.clone()) as usize;
        unsafe {
            tun2proxy_set_traffic_status_callback(
                callback_interval_seconds,
                Some(traffic_status_trampoline),
                traffic_ctx as *mut c_void,
            );
        }

        let mtu = if parsed.mtu == 0 { 1500 } else { parsed.mtu };
        bridge.on_state_changed(1, "Starting tun2proxy worker");
        bridge.on_log(
            3,
            &format!(
                "proxy={} compatProfile={} udpPolicy={} dnsMode={} dnsResolver={} mtu={} connectTimeoutMs={} tcpTimeoutMs={} statsIntervalSeconds={} authEnabled={}",
                redact_proxy_url(&proxy_url),
                compat_profile,
                udp_policy,
                match dns_mode { ArgDns::Virtual => "virtual", ArgDns::OverTcp => "over-tcp", ArgDns::Direct => "direct" },
                parsed.dns_resolver,
                mtu,
                parsed.connect_timeout_ms,
                parsed.tcp_timeout_ms,
                callback_interval_seconds,
                parsed.auth_enabled.unwrap_or(false),
            ),
        );
        if use_udpgw {
            bridge.on_log(2, &format!("UDPGW enabled via {:?}. UDP packets will be encapsulated over TCP.", parsed.udpgw_server));
        } else if tcp_only_mode {
            bridge.on_log(
                2,
                "TorProxy TCP-only mode: DNS is handled inside the TUN; application UDP/QUIC is dropped before opening any upstream session.",
            );
        }
        bridge.on_log(
            2,
            "Using VpnService.Builder.addDisallowedApplication() to keep the VPN app process out of the tunnel.",
        );

        let cancellation_for_thread = cancellation.clone();
        let join = thread::spawn(move || {
            bridge.on_state_changed(2, "tun2proxy running");
            let event_bridge = bridge.clone();
            let runtime = match tokio::runtime::Builder::new_multi_thread()
                .on_thread_start(move || {
                    let bridge = event_bridge.clone();
                    tun2proxy::set_thread_traffic_events(Some(Box::new(move |level, event| {
                        bridge.on_log(level, event);
                    })));
                })
                .on_thread_stop(|| tun2proxy::set_thread_traffic_events(None))
                .enable_all().build() {
                Ok(rt) => rt,
                Err(err) => {
                    bridge.on_log(1, &format!("Failed to create Tokio runtime: {err}"));
                    bridge.on_state_changed(-1, "Failed to create Tokio runtime");
                    unsafe {
                        tun2proxy_set_traffic_status_callback(0, None, std::ptr::null_mut());
                        drop(Arc::from_raw(traffic_ctx as *const CallbackBridge));
                    }
                    return;
                }
            };

            let event_bridge = bridge.clone();
            tun2proxy::set_thread_traffic_events(Some(Box::new(move |level, event| event_bridge.on_log(level, event))));
            let result = runtime.block_on(general_run_async(args, mtu, false, cancellation_for_thread));
            tun2proxy::set_thread_traffic_events(None);
            log::info!("TPTRACE sid={sid} FORWARDING_RETURN");
            match result {
                Ok(_) => {
                    bridge.on_state_changed(0, "tun2proxy stopped");
                    bridge.on_log(3, "tun2proxy worker exited cleanly");
                }
                Err(err) => {
                    bridge.on_log(1, &format!("tun2proxy worker failed: {err}"));
                    bridge.on_state_changed(-1, "tun2proxy worker failed");
                }
            }

            unsafe {
                tun2proxy_set_traffic_status_callback(0, None, std::ptr::null_mut());
                drop(Arc::from_raw(traffic_ctx as *const CallbackBridge));
            }
        });

        self.worker = Some(WorkerControl { sid, cancellation, join });
        0
    }

    pub fn stop(&mut self) {
        if let Some(worker) = self.worker.take() {
            let sid = worker.sid;
            log::info!("TPTRACE sid={sid} RUST_STOP_ENTER");
            self.bridge.on_state_changed(0, "Stopping tun2proxy worker");
            worker.cancellation.cancel();
            log::info!("TPTRACE sid={sid} CANCEL_SENT");
            let result = worker.join.join();
            log::info!("TPTRACE sid={sid} JOIN_RETURNED ok={}", result.is_ok());
        }
    }

    pub fn version(&self) -> &'static str {
        ENGINE_VERSION
    }
}

impl Drop for EngineHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

fn build_proxy_arg(config: &EngineConfigWire, proxy_url: &str) -> Result<ArgProxy, String> {
    let mut proxy = ArgProxy::try_from(proxy_url)
        .map_err(|_| "Invalid proxy endpoint or unable to resolve proxy host".to_string())?;

    let auth_enabled = config.auth_enabled.unwrap_or(proxy.credentials.is_some());
    if auth_enabled {
        let username = config.proxy_username.as_deref().unwrap_or("");
        let password = config.proxy_password.as_deref().unwrap_or("");
        proxy.credentials = Some(UserKey::new(username.to_string(), password.to_string()));
    } else {
        proxy.credentials = None;
    }

    Ok(proxy)
}

fn build_proxy_url(config: &EngineConfigWire) -> String {
    if config.proxy_host.as_deref().unwrap_or("").trim().is_empty() {
        return config.proxy_url.clone();
    }
    let scheme = config
        .proxy_scheme
        .as_deref()
        .unwrap_or_else(|| if config.proxy_url.starts_with("socks5://") { "socks5" } else { "http" })
        .trim()
        .to_ascii_lowercase();

    let host = config.proxy_host.as_deref().unwrap_or("").trim();
    let host = normalize_host(host);
    let port = config.proxy_port.unwrap_or(0);

    let mut url = String::new();
    url.push_str(&scheme);
    url.push_str("://");

    url.push_str(&host);
    if port > 0 {
        url.push(':');
        url.push_str(&port.to_string());
    }
    url
}

fn normalize_host(host: &str) -> String {
    let trimmed = host.trim();
    if trimmed.contains(':') && !trimmed.starts_with('[') && !trimmed.ends_with(']') {
        format!("[{trimmed}]")
    } else {
        trimmed.to_string()
    }
}

fn redact_proxy_url(raw: &str) -> String {
    if let Some((scheme, rest)) = raw.split_once("://") {
        if let Some(at_index) = rest.find('@') {
            let tail = &rest[at_index + 1..];
            return format!("{scheme}://***@{tail}");
        }
    }
    raw.to_string()
}

fn parse_dns_ip(raw: &str) -> Result<IpAddr, String> {
    let candidate = raw.trim();
    if candidate.is_empty() {
        return Err("Invalid DNS resolver: empty value".to_string());
    }

    let host = if let Some(stripped) = candidate.strip_prefix('[') {
        stripped.split(']').next().unwrap_or(stripped)
    } else if candidate.matches(':').count() == 1 {
        candidate.rsplit_once(':').map(|(left, _)| left).unwrap_or(candidate)
    } else {
        candidate
    };

    host.parse::<IpAddr>()
        .map_err(|_| format!("Invalid DNS resolver: {raw}"))
}

unsafe extern "C" fn traffic_status_trampoline(status: *const TrafficStatus, ctx: *mut c_void) {
    if status.is_null() || ctx.is_null() {
        return;
    }
    let status = unsafe { &*status };
    let bridge = unsafe { &*(ctx as *const CallbackBridge) };
    bridge.on_stats(status.tx, status.rx);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn config(auth_enabled: bool) -> EngineConfigWire {
        EngineConfigWire {
            trace_session: 0,
            proxy_scheme: Some("http".into()), proxy_host: Some("127.0.0.1".into()), proxy_port: Some(12321),
            auth_enabled: Some(auth_enabled), proxy_username: Some("u_name.country-gh@host".into()),
            proxy_password: Some(" p@ss:_session-a/b%?雪 ".into()), ..Default::default()
        }
    }

    #[test]
    fn credentials_preserve_bytes_and_never_enter_endpoint_url() {
        let cfg = config(true);
        let url = build_proxy_url(&cfg);
        assert_eq!(url, "http://127.0.0.1:12321");
        let proxy = build_proxy_arg(&cfg, &url).unwrap();
        let credentials = proxy.credentials.unwrap();
        assert_eq!(credentials.username, cfg.proxy_username.unwrap());
        assert_eq!(credentials.password, cfg.proxy_password.unwrap());
    }
    #[test]
    fn explicit_auth_off_discards_stale_fields_and_url_credentials() {
        let cfg = config(false);
        let proxy = build_proxy_arg(&cfg, "http://old:secret@127.0.0.1:12321").unwrap();
        assert!(proxy.credentials.is_none());
    }
    #[test]
    fn socks_credentials_do_not_undergo_url_encoding() {
        let mut cfg = config(true);
        cfg.proxy_scheme = Some("socks5".into());
        let proxy = build_proxy_arg(&cfg, &build_proxy_url(&cfg)).unwrap();
        assert_eq!(proxy.credentials.unwrap().password, cfg.proxy_password.unwrap());
    }
    #[test]
    fn ipv6_endpoint_is_valid_without_dns_lookup() {
        let mut cfg = config(false);
        cfg.proxy_host = Some("::1".into());
        assert_eq!(build_proxy_arg(&cfg, &build_proxy_url(&cfg)).unwrap().addr.ip(), "::1".parse::<IpAddr>().unwrap());
    }
    #[test]
    fn dns_ip_parsing_accepts_both_numeric_families() {
        for raw in ["1.1.1.1", "1.1.1.1:53", "[2606:4700:4700::1111]:53", "2606:4700:4700::1111"] {
            assert!(parse_dns_ip(raw).is_ok(), "{raw}");
        }
        assert!(parse_dns_ip("dns.example").is_err());
        assert!(parse_dns_ip("").is_err());
    }
}
