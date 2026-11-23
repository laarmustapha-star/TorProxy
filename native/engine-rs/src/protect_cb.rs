pub struct ProtectRequest {
    pub socket_fd: i32,
}

impl ProtectRequest {
    pub fn new(socket_fd: i32) -> Self {
        Self { socket_fd }
    }
}
