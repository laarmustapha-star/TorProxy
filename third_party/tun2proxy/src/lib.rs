#[cfg(feature = "udpgw")]
use crate::udpgw::UdpGwClient;
use crate::{
    directions::{IncomingDataEvent, IncomingDirection, OutgoingDirection},
    http::HttpManager,
    no_proxy::NoProxyManager,
    session_info::{IpProtocol, SessionInfo},
    virtual_dns::VirtualDns,
};
pub use clap::ValueEnum;
use ipstack::{IpStackStream, IpStackTcpStream, IpStackUdpStream};
use proxy_handler::{ProxyHandler, ProxyHandlerManager};
use socks::SocksProxyManager;
pub use socks5_impl::protocol::UserKey;
#[cfg(feature = "udpgw")]
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddrV4, SocketAddrV6};
use std::{
    time::Duration,
    io::ErrorKind,
    net::{IpAddr, SocketAddr},
    sync::Arc,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt},
    net::{TcpSocket, TcpStream, UdpSocket},
    sync::{Mutex, mpsc::Receiver},
};
pub use tokio_util::sync::CancellationToken;
use tproxy_config::is_private_ip;
pub use tun::DEFAULT_MTU;
use udp_stream::UdpStream;
#[cfg(feature = "udpgw")]
use udpgw::{UDPGW_KEEPALIVE_TIME, UDPGW_MAX_CONNECTIONS, UdpGwClientStream, UdpGwResponse};

pub use {
    args::{ArgDns, ArgProxy, ArgVerbosity, Args, ProxyType},
    error::{BoxError, Error, Result},
    traffic_status::{TrafficStatus, tun2proxy_set_traffic_status_callback},
};

#[cfg(feature = "mimalloc")]
#[global_allocator]
static ALLOC: mimalloc::MiMalloc = mimalloc::MiMalloc;

pub use general_api::general_run_async;

pub const FORCE_EXIT_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(2);

mod android;
mod args;
mod directions;
mod dns;
mod dump_logger;
mod error;
mod general_api;
mod http;
mod no_proxy;
mod proxy_handler;
mod session_info;
pub mod socket_transfer;
mod socks;
mod traffic_status;
#[cfg(feature = "udpgw")]
pub mod udpgw;
mod virtual_dns;
#[doc(hidden)]
pub mod win_svc;

const DNS_PORT: u16 = 53;

#[allow(unused)]
#[derive(Hash, Copy, Clone, Eq, PartialEq, Debug)]
#[cfg_attr(
    target_os = "linux",
    derive(bincode::Encode, bincode::Decode, serde::Serialize, serde::Deserialize)
)]
pub enum SocketProtocol {
    Tcp,
    Udp,
}

#[allow(unused)]
#[derive(Hash, Copy, Clone, Eq, PartialEq, Debug)]
#[cfg_attr(
    target_os = "linux",
    derive(bincode::Encode, bincode::Decode, serde::Serialize, serde::Deserialize)
)]
pub enum SocketDomain {
    IpV4,
    IpV6,
}

impl From<IpAddr> for SocketDomain {
    fn from(value: IpAddr) -> Self {
        match value {
            IpAddr::V4(_) => Self::IpV4,
            IpAddr::V6(_) => Self::IpV6,
        }
    }
}

struct SocketQueue {
    tcp_v4: Mutex<Receiver<TcpSocket>>,
    tcp_v6: Mutex<Receiver<TcpSocket>>,
    udp_v4: Mutex<Receiver<UdpSocket>>,
    udp_v6: Mutex<Receiver<UdpSocket>>,
}

impl SocketQueue {
    async fn recv_tcp(&self, domain: SocketDomain) -> Result<TcpSocket, std::io::Error> {
        match domain {
            SocketDomain::IpV4 => &self.tcp_v4,
            SocketDomain::IpV6 => &self.tcp_v6,
        }
        .lock()
        .await
        .recv()
        .await
        .ok_or(ErrorKind::Other.into())
    }
    async fn recv_udp(&self, domain: SocketDomain) -> Result<UdpSocket, std::io::Error> {
        match domain {
            SocketDomain::IpV4 => &self.udp_v4,
            SocketDomain::IpV6 => &self.udp_v6,
        }
        .lock()
        .await
        .recv()
        .await
        .ok_or(ErrorKind::Other.into())
    }
}

async fn create_tcp_stream(socket_queue: &Option<Arc<SocketQueue>>, peer: SocketAddr, timeout: Duration) -> std::io::Result<TcpStream> {
    tokio::time::timeout(timeout, async { match &socket_queue {
        None => TcpStream::connect(peer).await,
        Some(queue) => queue.recv_tcp(peer.ip().into()).await?.connect(peer).await,
    }}).await.map_err(|_| std::io::Error::new(ErrorKind::TimedOut, "Proxy TCP connection timed out"))?
}

trait ProxyIo: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> ProxyIo for T {}

type ProxyTls = (tokio_rustls::TlsConnector, tokio_rustls::rustls::pki_types::ServerName<'static>);

use tokio_rustls::rustls::{
    self, client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier},
    crypto::{verify_tls12_signature, verify_tls13_signature, WebPkiSupportedAlgorithms},
    pki_types::{CertificateDer, ServerName, UnixTime}, DigitallySignedStruct, SignatureScheme,
};

#[derive(Debug)]
struct PinnedProxyCertificate {
    expected: [u8; 32],
    algorithms: WebPkiSupportedAlgorithms,
}

impl ServerCertVerifier for PinnedProxyCertificate {
    fn verify_server_cert(
        &self, leaf: &CertificateDer<'_>, _: &[CertificateDer<'_>],
        _: &ServerName<'_>, _: &[u8], _: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        let hash = ring::digest::digest(&ring::digest::SHA256, leaf.as_ref());
        if hash.as_ref() != self.expected.as_slice() {
            return Err(rustls::Error::General("Proxy certificate fingerprint differs".into()));
        }
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self, message: &[u8], certificate: &CertificateDer<'_>, signature: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls12_signature(message, certificate, signature, &self.algorithms)
    }

    fn verify_tls13_signature(
        &self, message: &[u8], certificate: &CertificateDer<'_>, signature: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(message, certificate, signature, &self.algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algorithms.supported_schemes()
    }
}

fn proxy_tls(name: String, fingerprint: Option<&str>) -> crate::Result<ProxyTls> {
    let server = ServerName::try_from(name).map_err(|_| "Invalid proxy TLS server name")?;
    let provider = rustls::crypto::ring::default_provider();
    let algorithms = provider.signature_verification_algorithms;
    let builder = rustls::ClientConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, e))?;
    let config = if let Some(pin) = fingerprint.filter(|value| !value.is_empty()) {
        if pin.len() != 64 || !pin.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err("Invalid proxy certificate fingerprint".into());
        }
        let mut expected = [0; 32];
        for (i, byte) in expected.iter_mut().enumerate() {
            *byte = u8::from_str_radix(&pin[i * 2..i * 2 + 2], 16)
                .map_err(|_| "Invalid proxy certificate fingerprint")?;
        }
        builder.dangerous()
            .with_custom_certificate_verifier(Arc::new(PinnedProxyCertificate { expected, algorithms }))
            .with_no_client_auth()
    } else {
        let roots = rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        builder.with_root_certificates(roots).with_no_client_auth()
    };
    Ok((tokio_rustls::TlsConnector::from(Arc::new(config)), server))
}

async fn open_proxy_stream(
    socket_queue: &Option<Arc<SocketQueue>>,
    peer: SocketAddr,
    timeout: Duration,
    tls: Option<&ProxyTls>,
) -> std::io::Result<Box<dyn ProxyIo>> {
    let socket = create_tcp_stream(socket_queue, peer, timeout).await?;
    if let Some((connector, server)) = tls {
        let stream = tokio::time::timeout(timeout, connector.connect(server.clone(), socket))
            .await.map_err(|_| std::io::Error::new(ErrorKind::TimedOut, "Proxy TLS handshake timed out"))??;
        return Ok(Box::new(stream));
    }
    Ok(Box::new(socket))
}

async fn create_udp_stream(socket_queue: &Option<Arc<SocketQueue>>, peer: SocketAddr) -> std::io::Result<UdpStream> {
    match &socket_queue {
        None => UdpStream::connect(peer).await,
        Some(queue) => {
            let socket = queue.recv_udp(peer.ip().into()).await?;
            socket.connect(peer).await?;
            UdpStream::from_tokio(socket, peer).await
        }
    }
}

/// Run the proxy server
/// # Arguments
/// * `device` - The network device to use
/// * `mtu` - The MTU of the network device
/// * `args` - The arguments to use
/// * `shutdown_token` - The token to exit the server
/// # Returns
/// * The number of sessions while exiting
pub async fn run<D>(device: D, mtu: u16, args: Args, shutdown_token: CancellationToken) -> crate::Result<usize>
where
    D: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    log::info!("{} {} starting...", env!("CARGO_PKG_NAME"), version_info!());
    log::info!("Proxy {} server: {}", args.proxy.proxy_type, args.proxy.addr);

    let server_addr = args.proxy.addr;
    let key = args.proxy.credentials.clone();
    let dns_addr = args.dns_addr;
    let ipv6_enabled = args.ipv6_enabled;
    let connect_timeout = Duration::from_secs(args.connect_timeout.max(1));
    let proxy_tls = args.proxy_tls_name.clone().map(|name| proxy_tls(name, args.proxy_tls_fingerprint.as_deref())).transpose()?;
    if proxy_tls.is_some() {
        if !args.udp_drop || args.dns == ArgDns::Direct {
            return Err("Proxy TLS requires TCP-only forwarding and non-direct DNS".into());
        }
        #[cfg(feature = "udpgw")]
        if args.udpgw_server.is_some() {
            return Err("UDP relay is unavailable with proxy TLS".into());
        }
    }
    let virtual_dns = if args.dns == ArgDns::Virtual {
        Some(Arc::new(Mutex::new(VirtualDns::new(args.virtual_dns_pool))))
    } else {
        None
    };

    #[cfg(target_os = "linux")]
    let socket_queue = match args.socket_transfer_fd {
        None => None,
        Some(fd) => {
            use crate::socket_transfer::{reconstruct_socket, reconstruct_transfer_socket, request_sockets};
            use tokio::sync::mpsc::channel;

            let fd = reconstruct_socket(fd)?;
            let socket = reconstruct_transfer_socket(fd)?;
            let socket = Arc::new(Mutex::new(socket));

            macro_rules! create_socket_queue {
                ($domain:ident) => {{
                    const SOCKETS_PER_REQUEST: usize = 64;

                    let socket = socket.clone();
                    let (tx, rx) = channel(SOCKETS_PER_REQUEST);
                    tokio::spawn(async move {
                        loop {
                            let sockets =
                                match request_sockets(socket.lock().await, SocketDomain::$domain, SOCKETS_PER_REQUEST as u32).await {
                                    Ok(sockets) => sockets,
                                    Err(err) => {
                                        log::warn!("Socket allocation request failed: {err}");
                                        continue;
                                    }
                                };
                            for s in sockets {
                                if let Err(_) = tx.send(s).await {
                                    return;
                                }
                            }
                        }
                    });
                    Mutex::new(rx)
                }};
            }

            Some(Arc::new(SocketQueue {
                tcp_v4: create_socket_queue!(IpV4),
                tcp_v6: create_socket_queue!(IpV6),
                udp_v4: create_socket_queue!(IpV4),
                udp_v6: create_socket_queue!(IpV6),
            }))
        }
    };

    #[cfg(not(target_os = "linux"))]
    let socket_queue = None;

    use socks5_impl::protocol::Version::{V4, V5};
    let mgr: Arc<dyn ProxyHandlerManager> = match args.proxy.proxy_type {
        ProxyType::Socks5 => Arc::new(SocksProxyManager::new(server_addr, V5, key)),
        ProxyType::Socks4 => Arc::new(SocksProxyManager::new(server_addr, V4, key)),
        ProxyType::Http => Arc::new(HttpManager::new(server_addr, key)),
        ProxyType::None => Arc::new(NoProxyManager::new()),
    };

    let mut ipstack_config = ipstack::IpStackConfig::default();
    ipstack_config.mtu(mtu)?;
    let mut tcp_cfg = ipstack::TcpConfig::default();
    tcp_cfg.timeout = std::time::Duration::from_secs(args.tcp_timeout);
    ipstack_config.with_tcp_config(tcp_cfg);
    ipstack_config.udp_timeout(std::time::Duration::from_secs(args.udp_timeout));

    let mut ip_stack = ipstack::IpStack::new(ipstack_config, device);

    #[cfg(feature = "udpgw")]
    let udpgw_client = args.udpgw_server.map(|addr| {
        log::info!("UDP Gateway enabled, server: {addr}");
        use std::time::Duration;
        let client = Arc::new(UdpGwClient::new(
            mtu,
            args.udpgw_connections.unwrap_or(UDPGW_MAX_CONNECTIONS),
            args.udpgw_keepalive.map(Duration::from_secs).unwrap_or(UDPGW_KEEPALIVE_TIME),
            args.udp_timeout,
            addr,
        ));
        let client_keepalive = client.clone();
        let shutdown_clone = shutdown_token.clone();
        tokio::spawn(async move {
            if let Err(err) = client_keepalive.heartbeat_task(shutdown_clone).await {
                log::error!("UDP Gateway heartbeat task error: {err}");
            }
        });
        client
    });

    let task_count = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
    use std::sync::atomic::Ordering::Relaxed;

    loop {
        let task_count = task_count.clone();
        let virtual_dns = virtual_dns.clone();
        let ip_stack_stream = tokio::select! {
            _ = shutdown_token.cancelled() => {
                log::info!("Shutdown received");
                break;
            }
            ip_stack_stream = ip_stack.accept() => {
                ip_stack_stream?
            }
        };
        let max_sessions = args.max_sessions;
        match ip_stack_stream {
            IpStackStream::Tcp(tcp) => {
                if task_count.load(Relaxed) >= max_sessions {
                    if args.exit_on_fatal_error {
                        log::info!("Too many sessions that over {max_sessions}, exiting...");
                        break;
                    }
                    log::warn!("Too many sessions that over {max_sessions}, dropping new session");
                    continue;
                }
                log::trace!("Session count {}", task_count.fetch_add(1, Relaxed).saturating_add(1));
                let mut info = SessionInfo::new(tcp.local_addr(), tcp.peer_addr(), IpProtocol::Tcp);
                let flow = report_flow(info);
                if info.dst.port() == DNS_PORT && args.dns == ArgDns::Virtual {
                    let dns = virtual_dns.clone().expect("Virtual DNS mode creates a cache");
                    tokio::spawn(async move {
                        if let Err(err) = handle_virtual_dns_tcp_session(tcp, dns, flow).await {
                            log::debug!("Virtual TCP DNS session ended: {err}");
                        }
                        task_count.fetch_sub(1, Relaxed);
                    });
                    continue;
                }
                if info.dst.port() == DNS_PORT && args.dns == ArgDns::OverTcp && is_dns_stub(info.dst.ip()) {
                    info.dst.set_ip(dns_addr);
                }
                let domain_name = if let Some(virtual_dns) = &virtual_dns {
                    let mut virtual_dns = virtual_dns.lock().await;
                    virtual_dns.touch_ip(&tcp.peer_addr().ip());
                    virtual_dns.resolve_ip(&tcp.peer_addr().ip()).cloned()
                } else {
                    None
                };
                let proxy_handler = mgr.new_proxy_handler(info, domain_name, false).await?;
                let socket_queue = socket_queue.clone();
                let proxy_tls = proxy_tls.clone();
                tokio::spawn(async move {
                    if let Err(err) = handle_tcp_session(tcp, proxy_handler, socket_queue, connect_timeout, flow, proxy_tls.as_ref()).await {
                        log::error!("{info} error \"{err}\"");
                    }
                    log::trace!("Session count {}", task_count.fetch_sub(1, Relaxed).saturating_sub(1));
                });
            }
            IpStackStream::Udp(udp) => {
                // Handle DNS locally or convert it to TCP. All other UDP is
                // discarded before task accounting, UDPGW, or proxy handshake.
                if should_drop_udp(&args, udp.peer_addr().port()) {
                    log::trace!("Dropping application UDP to {}", udp.peer_addr());
                    continue;
                }
                if task_count.load(Relaxed) >= max_sessions {
                    if args.exit_on_fatal_error {
                        log::info!("Too many sessions that over {max_sessions}, exiting...");
                        break;
                    }
                    log::warn!("Too many sessions that over {max_sessions}, dropping new session");
                    continue;
                }
                log::trace!("Session count {}", task_count.fetch_add(1, Relaxed).saturating_add(1));
                let mut info = SessionInfo::new(udp.local_addr(), udp.peer_addr(), IpProtocol::Udp);
                let flow = report_flow(info);
                if info.dst.port() == DNS_PORT {
                    if is_private_ip(info.dst.ip()) || is_dns_stub(info.dst.ip()) {
                        info.dst.set_ip(dns_addr); // !!! Here we change the destination address to remote DNS server!!!
                    }
                    if args.dns == ArgDns::OverTcp {
                        info.protocol = IpProtocol::Tcp;
                        let proxy_handler = mgr.new_proxy_handler(info, None, false).await?;
                        let socket_queue = socket_queue.clone();
                        let proxy_tls = proxy_tls.clone();
                        tokio::spawn(async move {
                            if let Err(err) = handle_dns_over_tcp_session(udp, proxy_handler, socket_queue, ipv6_enabled, connect_timeout, flow, proxy_tls.as_ref()).await {
                                log::error!("{info} error \"{err}\"");
                            }
                            log::trace!("Session count {}", task_count.fetch_sub(1, Relaxed).saturating_sub(1));
                        });
                        continue;
                    }
                    if args.dns == ArgDns::Virtual {
                        tokio::spawn(async move {
                            if let Some(virtual_dns) = virtual_dns {
                                if let Err(err) = handle_virtual_dns_session(udp, virtual_dns, flow).await {
                                    log::error!("{info} error \"{err}\"");
                                }
                            }
                            log::trace!("Session count {}", task_count.fetch_sub(1, Relaxed).saturating_sub(1));
                        });
                        continue;
                    }
                    assert_eq!(args.dns, ArgDns::Direct);
                }
                let domain_name = if let Some(virtual_dns) = &virtual_dns {
                    let mut virtual_dns = virtual_dns.lock().await;
                    virtual_dns.touch_ip(&udp.peer_addr().ip());
                    virtual_dns.resolve_ip(&udp.peer_addr().ip()).cloned()
                } else {
                    None
                };
                #[cfg(feature = "udpgw")]
                if let Some(udpgw) = udpgw_client.clone() {
                    let tcp_src = match udp.peer_addr() {
                        SocketAddr::V4(_) => SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0)),
                        SocketAddr::V6(_) => SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, 0, 0, 0)),
                    };
                    let tcpinfo = SessionInfo::new(tcp_src, udpgw.get_udpgw_server_addr(), IpProtocol::Tcp);
                    let proxy_handler = mgr.new_proxy_handler(tcpinfo, None, false).await?;
                    let queue = socket_queue.clone();
                    tokio::spawn(async move {
                        let dst = info.dst; // real UDP destination address
                        let dst_addr = match domain_name {
                            Some(ref d) => socks5_impl::protocol::Address::from((d.clone(), dst.port())),
                            None => dst.into(),
                        };
                        if let Err(e) = handle_udp_gateway_session(udp, udpgw, &dst_addr, proxy_handler, queue, ipv6_enabled, connect_timeout).await {
                            log::info!("Ending {info} with \"{e}\"");
                        }
                        log::trace!("Session count {}", task_count.fetch_sub(1, Relaxed).saturating_sub(1));
                    });
                    continue;
                }
                match mgr.new_proxy_handler(info, domain_name, true).await {
                    Ok(proxy_handler) => {
                        let socket_queue = socket_queue.clone();
                        tokio::spawn(async move {
                            let ty = args.proxy.proxy_type;
                            if let Err(err) = handle_udp_associate_session(udp, ty, proxy_handler, socket_queue, ipv6_enabled, connect_timeout).await {
                                log::info!("Ending {info} with \"{err}\"");
                            }
                            log::trace!("Session count {}", task_count.fetch_sub(1, Relaxed).saturating_sub(1));
                        });
                    }
                    Err(e) => {
                        log::error!("Failed to create UDP connection: {e}");
                        task_count.fetch_sub(1, Relaxed);
                    }
                }
            }
            IpStackStream::UnknownTransport(u) => {
                let len = u.payload().len();
                log::info!("#0 unhandled transport - Ip Protocol {:?}, length {}", u.ip_protocol(), len);
                continue;
            }
            IpStackStream::UnknownNetwork(pkt) => {
                log::info!("#0 unknown transport - {} bytes", pkt.len());
                continue;
            }
        }
    }
    Ok(task_count.load(Relaxed))
}

fn should_drop_udp(args: &Args, destination_port: u16) -> bool {
    args.udp_drop && !(destination_port == DNS_PORT && args.dns != ArgDns::Direct)
}

fn is_dns_stub(address: IpAddr) -> bool {
    address == IpAddr::V4(std::net::Ipv4Addr::new(198, 18, 0, 1))
}

type TrafficEventSink = Box<dyn Fn(i32, &str)>;
thread_local! {
    static TRAFFIC_EVENTS: std::cell::RefCell<Option<TrafficEventSink>> =
        const { std::cell::RefCell::new(None) };
}

pub fn set_thread_traffic_events(sink: Option<TrafficEventSink>) {
    TRAFFIC_EVENTS.with(|slot| *slot.borrow_mut() = sink);
}

fn report_flow(info: SessionInfo) -> u64 {
    let id = info.id();
    let protocol = if info.protocol == IpProtocol::Tcp { 6 } else { 17 };
    send_log(52, &format!("{id}|{protocol}|{}|{}|{}|{}",
        info.src.ip(), info.src.port(), info.dst.ip(), info.dst.port()));
    id
}

fn send_log(level: i32, value: &str) {
    TRAFFIC_EVENTS.with(|slot| {
        if let Some(sink) = slot.borrow().as_ref() {
            sink(level, value);
        }
    });
}

fn emit_traffic_event(flow: u64, kind: &str, target: &str, qtype: u16) {
    if target.is_empty() || target.len() > 260 ||
        !target.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-:[]".contains(&b)) {
        return;
    }
    send_log(51, &format!("{flow}|{kind}|{target}|{qtype}"));
}

fn report_dns(flow: u64, kind: &str, data: &[u8]) {
    if let Ok(message) = dns::parse_data_to_dns_message(data, false) {
        for question in message.queries() {
            emit_traffic_event(flow, kind, &question.name().to_ascii(), u16::from(question.query_type()));
        }
    }
}

async fn handle_virtual_dns_tcp_session<S>(mut stream: S, dns: Arc<Mutex<VirtualDns>>, flow: u64) -> crate::Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    loop {
        let length = match stream.read_u16().await {
            Ok(length) if length >= 12 => length as usize,
            Ok(_) => return Err("Invalid TCP DNS frame length".into()),
            Err(err) if err.kind() == ErrorKind::UnexpectedEof => return Ok(()),
            Err(err) => return Err(err.into()),
        };
        let mut query = vec![0; length];
        stream.read_exact(&mut query).await?;
        let (response, _, _) = dns.lock().await.generate_query(&query)?;
        stream.write_u16(u16::try_from(response.len())?).await?;
        stream.write_all(&response).await?;
        report_dns(flow, "DNS_LOCAL", &query);
    }
}

// TCP reads can contain a partial frame or several frames. Keep incomplete
// bytes between reads, rather than assuming read() returns a DNS message.
fn take_dns_frames(pending: &mut Vec<u8>) -> crate::Result<Vec<Vec<u8>>> {
    let mut messages = Vec::new();
    while pending.len() >= 2 {
        let length = u16::from_be_bytes([pending[0], pending[1]]) as usize;
        if length < 12 {
            return Err("Invalid TCP DNS frame length".into());
        }
        if pending.len() < length + 2 {
            break;
        }
        messages.push(pending[2..length + 2].to_vec());
        pending.drain(..length + 2);
    }
    Ok(messages)
}

async fn handle_virtual_dns_session(mut udp: IpStackUdpStream, dns: Arc<Mutex<VirtualDns>>, flow: u64) -> crate::Result<()> {
    let mut buf = [0_u8; 4096];
    loop {
        let len = match udp.read(&mut buf).await {
            Err(e) => {
                // indicate UDP read fails not an error.
                log::debug!("Virtual DNS session closed: {e}");
                break;
            }
            Ok(len) => len,
        };
        if len == 0 {
            break;
        }
        let (msg, qname, ip) = dns.lock().await.generate_query(&buf[..len])?;
        udp.write_all(&msg).await?;
        report_dns(flow, "DNS_LOCAL", &buf[..len]);
        log::debug!("Virtual DNS query: {qname} -> {ip}");
    }
    Ok(())
}

async fn copy_and_record_traffic<R, W>(reader: &mut R, writer: &mut W, is_tx: bool) -> tokio::io::Result<u64>
where
    R: tokio::io::AsyncRead + Unpin + ?Sized,
    W: tokio::io::AsyncWrite + Unpin + ?Sized,
{
    let mut buf = vec![0; 8192];
    let mut total = 0;
    loop {
        match reader.read(&mut buf).await? {
            0 => break, // EOF
            n => {
                total += n as u64;
                let (tx, rx) = if is_tx { (n, 0) } else { (0, n) };
                if let Err(e) = crate::traffic_status::traffic_status_update(tx, rx) {
                    log::debug!("Record traffic status error: {e}");
                }
                writer.write_all(&buf[..n]).await?;
            }
        }
    }
    Ok(total)
}

async fn handle_tcp_session(
    mut tcp_stack: IpStackTcpStream,
    proxy_handler: Arc<Mutex<dyn ProxyHandler>>,
    socket_queue: Option<Arc<SocketQueue>>,
    connect_timeout: Duration,
    flow: u64,
    proxy_tls: Option<&ProxyTls>,
) -> crate::Result<()> {
    let (session_info, server_addr, domain) = {
        let handler = proxy_handler.lock().await;

        (handler.get_session_info(), handler.get_server_addr(), handler.get_domain_name())
    };

    let target = match domain {
        Some(name) => format!("{}:{}", name, session_info.dst.port()),
        None => session_info.dst.to_string(),
    };
    let mut server = match open_proxy_stream(&socket_queue, server_addr, connect_timeout, proxy_tls).await {
        Ok(stream) => stream,
        Err(e) => {
            emit_traffic_event(flow, "PROXY_UNREACHABLE", &target, 0);
            return Err(e.into());
        }
    };

    log::info!("Beginning {session_info}");

    if let Err(e) = handle_proxy_session(&mut server, proxy_handler.clone(), connect_timeout).await {
        emit_traffic_event(flow, "HANDSHAKE_FAILED", &target, 0);
        tcp_stack.shutdown().await?;
        return Err(e);
    }

    emit_traffic_event(flow, "TUNNEL_ACCEPTED", &target, 0);

    // A CONNECT response may arrive in the same read as tunnel data.
    // Deliver bytes already buffered by the proxy handler before copying sockets.
    {
        let mut handler = proxy_handler.lock().await;
        let buffered = handler.peek_data(OutgoingDirection::ToClient).buffer.to_vec();
        handler.consume_data(OutgoingDirection::ToClient, buffered.len());
        tcp_stack.write_all(&buffered).await?;
    }
    let (mut t_rx, mut t_tx) = tokio::io::split(tcp_stack);
    let (mut s_rx, mut s_tx) = tokio::io::split(server);

    let res = tokio::join!(
        async move {
            let r = copy_and_record_traffic(&mut t_rx, &mut s_tx, true).await;
            if let Err(err) = s_tx.shutdown().await {
                log::trace!("{session_info} s_tx shutdown error {err}");
            }
            r
        },
        async move {
            let r = copy_and_record_traffic(&mut s_rx, &mut t_tx, false).await;
            if let Err(err) = t_tx.shutdown().await {
                log::trace!("{session_info} t_tx shutdown error {err}");
            }
            r
        },
    );
    log::info!("Ending {session_info} with {res:?}");

    Ok(())
}

#[cfg(feature = "udpgw")]
async fn handle_udp_gateway_session(
    mut udp_stack: IpStackUdpStream,
    udpgw_client: Arc<UdpGwClient>,
    udp_dst: &socks5_impl::protocol::Address,
    proxy_handler: Arc<Mutex<dyn ProxyHandler>>,
    socket_queue: Option<Arc<SocketQueue>>,
    ipv6_enabled: bool,
    connect_timeout: Duration,
) -> crate::Result<()> {
    let proxy_server_addr = { proxy_handler.lock().await.get_server_addr() };
    let udp_mtu = udpgw_client.get_udp_mtu();
    let udp_timeout = udpgw_client.get_udp_timeout();

    let mut stream = loop {
        match udpgw_client.pop_server_connection_from_queue().await {
            Some(stream) => {
                if stream.is_closed() {
                    continue;
                } else {
                    break stream;
                }
            }
            None => {
                let mut tcp_server_stream = create_tcp_stream(&socket_queue, proxy_server_addr, connect_timeout).await?;
                if let Err(e) = handle_proxy_session(&mut tcp_server_stream, proxy_handler, connect_timeout).await {
                    return Err(format!("udpgw connection error: {e}").into());
                }
                break UdpGwClientStream::new(tcp_server_stream);
            }
        }
    };

    let tcp_local_addr = stream.local_addr();
    let sn = stream.serial_number();

    log::info!("[UdpGw] Beginning stream {} {} -> {}", sn, &tcp_local_addr, udp_dst);

    let Some(mut reader) = stream.get_reader() else {
        return Err("get reader failed".into());
    };

    let Some(mut writer) = stream.get_writer() else {
        return Err("get writer failed".into());
    };

    let mut tmp_buf = vec![0; udp_mtu.into()];

    loop {
        tokio::select! {
            len = udp_stack.read(&mut tmp_buf) => {
                let read_len = match len {
                    Ok(0) => {
                        log::info!("[UdpGw] Ending stream {} {} <> {}", sn, &tcp_local_addr, udp_dst);
                        break;
                    }
                    Ok(n) => n,
                    Err(e) => {
                        log::info!("[UdpGw] Ending stream {} {} <> {} with udp stack \"{}\"", sn, &tcp_local_addr, udp_dst, e);
                        break;
                    }
                };
                crate::traffic_status::traffic_status_update(read_len, 0)?;
                let sn = stream.serial_number();
                if let Err(e) = UdpGwClient::send_udpgw_packet(ipv6_enabled, &tmp_buf[0..read_len], udp_dst, sn, &mut writer).await {
                    log::info!("[UdpGw] Ending stream {} {} <> {} with send_udpgw_packet {}", sn, &tcp_local_addr, udp_dst, e);
                    break;
                }
                log::debug!("[UdpGw] stream {} {} -> {} send len {}", sn, &tcp_local_addr, udp_dst, read_len);
                stream.update_activity();
            }
            ret = UdpGwClient::recv_udpgw_packet(udp_mtu, udp_timeout, &mut reader) => {
                if let Ok((len, _)) = ret {
                    crate::traffic_status::traffic_status_update(0, len)?;
                }
                match ret {
                    Err(e) => {
                        log::warn!("[UdpGw] Ending stream {} {} <> {} with recv_udpgw_packet {}", sn, &tcp_local_addr, udp_dst, e);
                        stream.close();
                        break;
                    }
                    Ok((_, packet)) => match packet {
                        //should not received keepalive
                        UdpGwResponse::KeepAlive => {
                            log::error!("[UdpGw] Ending stream {} {} <> {} with recv keepalive", sn, &tcp_local_addr, udp_dst);
                            stream.close();
                            break;
                        }
                        //server udp may be timeout,can continue to receive udp data?
                        UdpGwResponse::Error => {
                            log::info!("[UdpGw] Ending stream {} {} <> {} with recv udp error", sn, &tcp_local_addr, udp_dst);
                            stream.update_activity();
                            continue;
                        }
                        UdpGwResponse::TcpClose => {
                            log::error!("[UdpGw] Ending stream {} {} <> {} with tcp closed", sn, &tcp_local_addr, udp_dst);
                            stream.close();
                            break;
                        }
                        UdpGwResponse::Data(data) => {
                            use socks5_impl::protocol::StreamOperation;
                            let len = data.len();
                            let f = data.header.flags;
                            log::debug!("[UdpGw] stream {sn} {} <- {} receive {f} len {len}", &tcp_local_addr, udp_dst);
                            if let Err(e) = udp_stack.write_all(&data.data).await {
                                log::error!("[UdpGw] Ending stream {} {} <> {} with send_udp_packet {}", sn, &tcp_local_addr, udp_dst, e);
                                break;
                            }
                        }
                    }
                }
                stream.update_activity();
            }
        }
    }

    if !stream.is_closed() {
        udpgw_client.store_server_connection_full(stream, reader, writer).await;
    }

    Ok(())
}

async fn handle_udp_associate_session(
    mut udp_stack: IpStackUdpStream,
    proxy_type: ProxyType,
    proxy_handler: Arc<Mutex<dyn ProxyHandler>>,
    socket_queue: Option<Arc<SocketQueue>>,
    ipv6_enabled: bool,
    connect_timeout: Duration,
) -> crate::Result<()> {
    use socks5_impl::protocol::{Address, StreamOperation, UdpHeader};

    let (session_info, server_addr, domain_name, udp_addr) = {
        let handler = proxy_handler.lock().await;
        (
            handler.get_session_info(),
            handler.get_server_addr(),
            handler.get_domain_name(),
            handler.get_udp_associate(),
        )
    };

    log::info!("Beginning {session_info}");

    // `_server` is meaningful here, it must be alive all the time
    // to ensure that UDP transmission will not be interrupted accidentally.
    let (_server, udp_addr) = match udp_addr {
        Some(udp_addr) => (None, udp_addr),
        None => {
            let mut server = create_tcp_stream(&socket_queue, server_addr, connect_timeout).await?;
            let udp_addr = handle_proxy_session(&mut server, proxy_handler.clone(), connect_timeout).await?;
            (Some(server), udp_addr.ok_or("udp associate failed")?)
        }
    };

    let mut udp_server = create_udp_stream(&socket_queue, udp_addr).await?;

    let mut buf1 = [0_u8; 4096];
    let mut buf2 = [0_u8; 4096];
    loop {
        tokio::select! {
            len = udp_stack.read(&mut buf1) => {
                let len = len?;
                if len == 0 {
                    break;
                }
                let buf1 = &buf1[..len];

                crate::traffic_status::traffic_status_update(len, 0)?;

                if let ProxyType::Socks4 | ProxyType::Socks5 = proxy_type {
                    let s5addr = if let Some(domain_name) = &domain_name {
                        Address::DomainAddress(domain_name.clone(), session_info.dst.port())
                    } else {
                        session_info.dst.into()
                    };

                    // Add SOCKS5 UDP header to the incoming data
                    let mut s5_udp_data = Vec::<u8>::new();
                    UdpHeader::new(0, s5addr).write_to_stream(&mut s5_udp_data)?;
                    s5_udp_data.extend_from_slice(buf1);

                    udp_server.write_all(&s5_udp_data).await?;
                } else {
                    udp_server.write_all(buf1).await?;
                }
            }
            len = udp_server.read(&mut buf2) => {
                let len = len?;
                if len == 0 {
                    break;
                }
                let buf2 = &buf2[..len];

                crate::traffic_status::traffic_status_update(0, len)?;

                if let ProxyType::Socks4 | ProxyType::Socks5 = proxy_type {
                    // Remove SOCKS5 UDP header from the server data
                    let header = UdpHeader::retrieve_from_stream(&mut &buf2[..])?;
                    let data = &buf2[header.len()..];

                    let buf = if session_info.dst.port() == DNS_PORT {
                        let mut message = dns::parse_data_to_dns_message(data, false)?;
                        if !ipv6_enabled {
                            dns::remove_ipv6_entries(&mut message);
                        }
                        message.to_vec()?
                    } else {
                        data.to_vec()
                    };

                    udp_stack.write_all(&buf).await?;
                } else {
                    udp_stack.write_all(buf2).await?;
                }
            }
        }
    }

    log::info!("Ending {session_info}");

    Ok(())
}

async fn handle_dns_over_tcp_session(
    mut udp_stack: IpStackUdpStream,
    proxy_handler: Arc<Mutex<dyn ProxyHandler>>,
    socket_queue: Option<Arc<SocketQueue>>,
    ipv6_enabled: bool,
    connect_timeout: Duration,
    flow: u64,
    proxy_tls: Option<&ProxyTls>,
) -> crate::Result<()> {
    let (session_info, server_addr) = {
        let handler = proxy_handler.lock().await;

        (handler.get_session_info(), handler.get_server_addr())
    };

    let mut server = open_proxy_stream(&socket_queue, server_addr, connect_timeout, proxy_tls).await?;

    log::info!("Beginning {session_info}");

    let _ = handle_proxy_session(&mut server, proxy_handler.clone(), connect_timeout).await?;

    let mut buf1 = [0_u8; 4096];
    let mut buf2 = [0_u8; 4096];
    let mut pending = Vec::new();
    loop {
        tokio::select! {
            len = udp_stack.read(&mut buf1) => {
                let len = len?;
                if len == 0 {
                    break;
                }
                let buf1 = &buf1[..len];

                _ = dns::parse_data_to_dns_message(buf1, false)?;

                // Insert the DNS message length in front of the payload
                let len = u16::try_from(buf1.len())?;
                let mut buf = Vec::with_capacity(std::mem::size_of::<u16>() + usize::from(len));
                buf.extend_from_slice(&len.to_be_bytes());
                buf.extend_from_slice(buf1);

                server.write_all(&buf).await?;

                crate::traffic_status::traffic_status_update(buf.len(), 0)?;
            }
            len = server.read(&mut buf2) => {
                let len = len?;
                if len == 0 {
                    break;
                }
                crate::traffic_status::traffic_status_update(0, len)?;
                pending.extend_from_slice(&buf2[..len]);
                for data in take_dns_frames(&mut pending)? {
                    let mut message = dns::parse_data_to_dns_message(&data, false)?;
                    if !ipv6_enabled {
                        dns::remove_ipv6_entries(&mut message);
                    }
                    udp_stack.write_all(&message.to_vec()?).await?;
                    for question in message.queries() {
                        emit_traffic_event(flow, "DNS_UPSTREAM", &question.name().to_ascii(), u16::from(question.query_type()));
                    }
                }
            }
        }
    }

    log::info!("Ending {session_info}");

    Ok(())
}

/// This function is used to handle the business logic of tun2proxy and SOCKS5 server.
/// When handling UDP proxy, the return value UDP associate IP address is the result of this business logic.
/// However, when handling TCP business logic, the return value Ok(None) is meaningless, just indicating that the operation was successful.
async fn handle_proxy_session(server: &mut (impl AsyncRead + AsyncWrite + Unpin), proxy_handler: Arc<Mutex<dyn ProxyHandler>>, timeout: Duration) -> crate::Result<Option<SocketAddr>> {
    tokio::time::timeout(timeout, handle_proxy_session_inner(server, proxy_handler))
        .await.map_err(|_| Error::from("Proxy handshake timed out"))?
}

async fn handle_proxy_session_inner(server: &mut (impl AsyncRead + AsyncWrite + Unpin), proxy_handler: Arc<Mutex<dyn ProxyHandler>>) -> crate::Result<Option<SocketAddr>> {
    let mut launched = false;
    let mut proxy_handler = proxy_handler.lock().await;
    let dir = OutgoingDirection::ToServer;
    let (mut tx, mut rx) = (0, 0);

    loop {
        if proxy_handler.connection_established() {
            break;
        }

        if !launched {
            let data = proxy_handler.peek_data(dir).buffer;
            let len = data.len();
            if len == 0 {
                return Err("proxy_handler launched went wrong".into());
            }
            server.write_all(data).await?;
            proxy_handler.consume_data(dir, len);
            tx += len;

            launched = true;
        }

        let mut buf = [0_u8; 4096];
        let len = server.read(&mut buf).await?;
        if len == 0 {
            return Err("server closed accidentially".into());
        }
        rx += len;
        let event = IncomingDataEvent {
            direction: IncomingDirection::FromServer,
            buffer: &buf[..len],
        };
        proxy_handler.push_data(event).await?;

        let data = proxy_handler.peek_data(dir).buffer;
        let len = data.len();
        if len > 0 {
            server.write_all(data).await?;
            proxy_handler.consume_data(dir, len);
            tx += len;
        }
    }
    crate::traffic_status::traffic_status_update(tx, rx)?;
    Ok(proxy_handler.get_udp_associate())
}

#[cfg(test)]
mod torproxy_tests {
    use super::*;
    use hickory_proto::{op::{Message, Query}, rr::{Name, RecordType}};
    use std::str::FromStr;

    fn query(record_type: RecordType) -> Vec<u8> {
        let mut msg = Message::new();
        msg.set_id(1234).set_recursion_desired(true)
            .add_query(Query::query(Name::from_str("example.com.").unwrap(), record_type));
        msg.to_vec().unwrap()
    }

    fn udp_packet(destination_port: u16, payload: &[u8]) -> Vec<u8> {
        let mut packet = vec![0; 28];
        packet[0] = 0x45;
        packet[2..4].copy_from_slice(&((28 + payload.len()) as u16).to_be_bytes());
        packet[8] = 64;
        packet[9] = 17;
        packet[12..16].copy_from_slice(&[10, 7, 0, 1]);
        packet[16..20].copy_from_slice(&[198, 18, 0, 1]);
        let mut sum: u32 = packet[..20].chunks_exact(2)
            .map(|pair| u16::from_be_bytes([pair[0], pair[1]]) as u32).sum();
        while sum > 0xffff { sum = (sum & 0xffff) + (sum >> 16); }
        packet[10..12].copy_from_slice(&(!(sum as u16)).to_be_bytes());
        packet[20..22].copy_from_slice(&35000_u16.to_be_bytes());
        packet[22..24].copy_from_slice(&destination_port.to_be_bytes());
        packet[24..26].copy_from_slice(&((8 + payload.len()) as u16).to_be_bytes());
        packet.extend_from_slice(payload);
        packet
    }

    #[tokio::test]
    async fn tun_pipeline_answers_dns_and_never_opens_http_udp_sessions() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mut args = Args::default();
        args.proxy = ArgProxy { proxy_type: ProxyType::Http, addr: listener.local_addr().unwrap(), credentials: None };
        args.dns = ArgDns::Virtual;
        args.udp_drop = true;
        let cancellation = CancellationToken::new();
        let (mut client, device) = tokio::io::duplex(16384);
        let worker = tokio::spawn(run(device, 1500, args, cancellation.clone()));
        client.write_all(&udp_packet(53, &query(RecordType::A))).await.unwrap();
        let mut buffer = [0; 4096];
        let length = tokio::time::timeout(Duration::from_secs(1), client.read(&mut buffer)).await.unwrap().unwrap();
        assert!(length > 28);
        let response = Message::from_vec(&buffer[28..length]).unwrap();
        assert_eq!(response.id(), 1234);
        assert_eq!(response.answers().len(), 1);
        client.write_all(&udp_packet(443, b"blocked-quic")).await.unwrap();
        assert!(tokio::time::timeout(Duration::from_millis(50), listener.accept()).await.is_err());
        cancellation.cancel();
        tokio::time::timeout(Duration::from_secs(1), worker).await.unwrap().unwrap().unwrap();
    }
    #[test]
    fn udp_policy_drops_quic_but_retains_handled_dns() {
        let mut args = Args::default();
        args.udp_drop = true;
        for mode in [ArgDns::Virtual, ArgDns::OverTcp] {
            args.dns = mode;
            assert!(should_drop_udp(&args, 443));
            assert!(should_drop_udp(&args, 123));
            assert!(!should_drop_udp(&args, 53));
        }
        args.dns = ArgDns::Direct;
        assert!(should_drop_udp(&args, 53));
        args.udp_drop = false;
        assert!(!should_drop_udp(&args, 443));
    }
    #[test]
    fn dns_decoder_retains_split_prefix_and_coalesced_frames() {
        let payload = query(RecordType::A);
        let mut wire = (payload.len() as u16).to_be_bytes().to_vec();
        wire.extend_from_slice(&payload);
        let mut pending = vec![wire[0]];
        assert!(take_dns_frames(&mut pending).unwrap().is_empty());
        pending.extend_from_slice(&wire[1..8]);
        assert!(take_dns_frames(&mut pending).unwrap().is_empty());
        pending.extend_from_slice(&wire[8..]);
        pending.extend_from_slice(&wire);
        assert_eq!(take_dns_frames(&mut pending).unwrap(), vec![payload.clone(), payload]);
        assert!(pending.is_empty());
        assert!(take_dns_frames(&mut vec![0, 1, 0]).is_err());
    }
    #[test]
    fn local_dns_answers_respect_the_question_type() {
        let mut dns = VirtualDns::new("198.18.0.0/15".parse().unwrap());
        for record_type in [RecordType::A, RecordType::AAAA, RecordType::HTTPS] {
            let (bytes, name, ip) = dns.generate_query(&query(record_type)).unwrap();
            assert_eq!(name, "example.com.");
            assert_eq!(dns.resolve_ip(&ip).unwrap(), "example.com");
            let response = Message::from_vec(&bytes).unwrap();
            assert_eq!(response.id(), 1234);
            assert_eq!(response.answers().len(), if record_type == RecordType::A {1} else {0});
            assert!(response.recursion_available());
        }
    }
    #[tokio::test]
    async fn virtual_tcp_dns_handles_fragmented_and_multiple_queries() {
        let dns = Arc::new(Mutex::new(VirtualDns::new("198.18.0.0/15".parse().unwrap())));
        let (mut client, server) = tokio::io::duplex(4096);
        let worker = tokio::spawn(handle_virtual_dns_tcp_session(server, dns, 0));
        let payload = query(RecordType::A);
        for _ in 0..2 {
            client.write_all(&[(payload.len() >> 8) as u8]).await.unwrap();
            tokio::task::yield_now().await;
            client.write_all(&[payload.len() as u8]).await.unwrap();
            client.write_all(&payload).await.unwrap();
            let length = client.read_u16().await.unwrap() as usize;
            let mut response = vec![0; length];
            client.read_exact(&mut response).await.unwrap();
            assert_eq!(Message::from_vec(&response).unwrap().answers().len(), 1);
        }
        client.shutdown().await.unwrap();
        worker.await.unwrap().unwrap();
    }
    #[tokio::test]
    async fn proxy_handshake_has_a_real_timeout() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = listener.local_addr().unwrap();
        let mut client = TcpStream::connect(endpoint).await.unwrap();
        let (_server, _) = listener.accept().await.unwrap();
        let manager = HttpManager::new(endpoint, None);
        let info = SessionInfo::new("10.7.0.1:32001".parse().unwrap(), "1.1.1.1:443".parse().unwrap(), IpProtocol::Tcp);
        let handler = manager.new_proxy_handler(info, None, false).await.unwrap();
        let result = handle_proxy_session(&mut client, handler, Duration::from_millis(30)).await;
        assert!(result.unwrap_err().to_string().contains("timed out"));
    }
}
