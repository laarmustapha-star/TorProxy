package com.example.proxyclient.ui;
// Host-only holder. Protocol tests run the production tester, not an Android UI.
public class ProfileDraft {
    public String proxyType = "HTTP", host = "127.0.0.1", port, username = "u_name.country-gh@x", password = " p@ss:_session-x/雪%? ";
    public boolean authEnabled = true;
    public int getPortOrDefault() { return Integer.parseInt(port); }
}
