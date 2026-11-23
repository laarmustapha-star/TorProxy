use ipstack::{IpStack, IpStackConfig, IpStackStream};
use tokio::io::AsyncWriteExt;
use std::future::pending;
fn main() {
    for (multi, shutdown) in [(false,false), (false,true), (true,false), (true,true)] {
        let mut builder = if multi {
            let mut b = tokio::runtime::Builder::new_multi_thread();
            b.worker_threads(2);
            b
        } else { tokio::runtime::Builder::new_current_thread() };
        let rt = builder.enable_all().build().unwrap();
        rt.block_on(async {
            let (mut peer, tun)=tokio::io::duplex(4096);
            let mut stack=IpStack::new(IpStackConfig::default(),tun);
            let mut syn=[0u8;40];
            syn[0]=0x45; syn[3]=40; syn[8]=64; syn[9]=6;
            syn[12..20].copy_from_slice(&[10,7,0,1,10,7,0,2]);
            syn[20..24].copy_from_slice(&[0x90,0x01,0x01,0xbb]);
            syn[32]=0x50; syn[33]=2; syn[34]=0x40;
            peer.write_all(&syn).await.unwrap();
            let IpStackStream::Tcp(tcp)=stack.accept().await.unwrap() else { panic!("expected TCP"); };
            if shutdown {
                let (tx,rx)=tokio::sync::oneshot::channel();
                tokio::spawn(async move {
                    tx.send(()).unwrap(); pending::<()>().await; drop((tcp,peer,stack));
                });
                rx.await.unwrap();
            } else {
                drop(tcp);
                // Same tuple becomes acceptable again only after the old session is removed.
                loop {
                    tokio::select! {
                        r=stack.accept()=>{assert!(matches!(r.unwrap(),IpStackStream::Tcp(_))); break;}
                        _=tokio::time::sleep(std::time::Duration::from_millis(10))=>peer.write_all(&syn).await.unwrap(),
                    }
                }
            }
        });
        drop(rt);
    }
    println!("PASS: live TCP cleanup, tuple reuse and runtime shutdown");
}
