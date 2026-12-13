package com.hackatime.intellij.plugin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

/** KI-54: proxy credentials must never reach the logs. */
public class ProxyMaskTest {

    @Test
    public void masksUserAndPassword() {
        assertEquals("https://***@proxy.example:8080", Hackatime.maskProxy("https://bob:s3cret@proxy.example:8080"));
        assertEquals("socks5://***@10.0.0.1:1080", Hackatime.maskProxy("socks5://bob:p@ss@10.0.0.1:1080"));
        assertEquals("***@proxy.example:3128", Hackatime.maskProxy("bob:s3cret@proxy.example:3128"));
        assertFalse(Hackatime.maskProxy("http://bob:s3cret@proxy.example:8080/path").contains("s3cret"));
    }

    @Test
    public void leavesProxyWithoutCredentialsAlone() {
        assertEquals("https://proxy.example:8080", Hackatime.maskProxy("https://proxy.example:8080"));
        assertEquals("http://proxy.example/a@b", Hackatime.maskProxy("http://proxy.example/a@b"));
        assertNull(Hackatime.maskProxy(null));
    }
}
